package app.eatwat.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

// On-device glucose forecast: feature construction plus the forward pass of the
// two-layer LSTM exported from PyTorch. A line-for-line port of the web
// version (src/forecast.ts); test/fixtures/golden.json checks both.
//
// Timestamps are milliseconds. Time of day is read as UTC, so `ts` must be
// local wall-clock time encoded as UTC (as in replay.json). For readings from
// the database, convert with [wallClock] first.

private const val STEP_MS = 15 * MIN_MS
private const val STEPS = 48
private const val TOLERANCE_MS = 450_000L
private const val CHANNELS = 3
private const val SIDE = 10
private const val LAYER_NORM_EPS = 1e-5
private const val QUANTILES = 5

/** Order of every per-horizon output, in minutes. Not sorted: index 0 is 30 minutes. */
val HORIZONS = listOf(30, 15, 60)

/** How far back [buildFeatures] looks before the origin. */
const val FORECAST_HISTORY_MS = (STEPS - 1) * STEP_MS + TOLERANCE_MS

data class ForecastReading(val ts: Long, val mgdl: Double)
data class ForecastMeal(val ts: Long, val carbs: Double?)

enum class Trend(val label: String) { RISING("↗ 上升"), FLAT("→ 平穩"), FALLING("↘ 下降") }

/** Values are mg/dL, ordered as [HORIZONS]. */
data class Forecast(val t: Long, val point: List<Double>, val low: List<Double>, val high: List<Double>, val trend: Trend)

class Features(
    val now: Double, // glucose at the origin, mg/dL
    val sequence: List<DoubleArray>, // STEPS x [relative glucose, mask, carbs]
    val side: DoubleArray,
)

class Linear(val weight: DoubleArray, val bias: DoubleArray) // weight is row-major, out x in

/** Gate order i, f, g, o. */
class LstmLayer(val input: Linear, val recurrent: Linear)

class ForecastModel(
    val scale: Double,
    val calibration: List<Double>, // ordered as HORIZONS
    val rise: Double,
    val fall: Double,
    val lstm: List<LstmLayer>,
    val stem: Linear,
    val blockNorm: Linear, // LayerNorm gain and bias
    val blockFirst: Linear,
    val blockSecond: Linear,
    val finalNorm: Linear,
    val point: Linear,
    val quantile: Linear,
    val event: Linear,
)

class ModelFormatException(message: String) : IllegalArgumentException(message)

private fun fail(message: String): Nothing = throw ModelFormatException(message)

private fun finite(value: Any?, name: String): Double {
    if (value !is Number) fail("model.json: bad $name")
    val v = value.toDouble()
    if (!v.isFinite()) fail("model.json: bad $name")
    return v
}

private fun JSONArray.ints(): List<Int> = (0 until length()).map { optInt(it, -1) }

fun loadModel(file: JSONObject): ForecastModel {
    val version = file.opt("version")
    if ((version as? Number)?.toDouble() != 1.0) fail("unsupported model version: $version")
    val kind = file.opt("kind")
    if (kind != "lstm") fail("unsupported model kind: $kind")
    val horizons = file.optJSONArray("horizons")?.ints()
    if (horizons != HORIZONS) fail("unexpected horizons: $horizons")

    val weights = file.optJSONObject("weights") ?: fail("model.json: missing weights")
    fun tensor(name: String, shape: List<Int>): DoubleArray {
        val entry = weights.optJSONObject(name)
        val got = entry?.optJSONArray("shape")?.ints()
        val data = entry?.optJSONArray("data")
        val size = shape.fold(1) { a, b -> a * b }
        if (got != shape || data == null || data.length() != size) fail("model.json: weight $name should have shape $shape, got $got")
        return DoubleArray(size) { finite(data.opt(it), name) }
    }
    fun linear(name: String, inputs: Int, outputs: Int) =
        Linear(tensor("$name.weight", listOf(outputs, inputs)), tensor("$name.bias", listOf(outputs)))
    fun norm(name: String, width: Int) = Linear(tensor("$name.weight", listOf(width)), tensor("$name.bias", listOf(width)))
    fun firstDim(name: String) = weights.optJSONObject(name)?.optJSONArray("shape")?.optInt(0, 0) ?: 0

    // Layer sizes come from the weights; every other shape is checked against them.
    val gates = firstDim("rnn.bias_ih_l0")
    val hidden = gates / 4
    val width = firstDim("body.body.0.bias")
    if (gates % 4 != 0 || hidden <= 0 || width <= 0) fail("model.json: missing weights")

    val lstm = (0..1).map { layer ->
        val inputs = if (layer == 0) CHANNELS else hidden
        LstmLayer(
            input = Linear(tensor("rnn.weight_ih_l$layer", listOf(4 * hidden, inputs)), tensor("rnn.bias_ih_l$layer", listOf(4 * hidden))),
            recurrent = Linear(tensor("rnn.weight_hh_l$layer", listOf(4 * hidden, hidden)), tensor("rnn.bias_hh_l$layer", listOf(4 * hidden))),
        )
    }
    val calibration = file.optJSONObject("calibration")
    val thresholds = file.optJSONObject("thresholds")

    return ForecastModel(
        scale = finite(file.opt("scale"), "scale"),
        calibration = HORIZONS.map { h -> finite(calibration?.opt(h.toString()), "calibration $h") },
        rise = finite(thresholds?.opt("rise"), "thresholds.rise"),
        fall = finite(thresholds?.opt("fall"), "thresholds.fall"),
        lstm = lstm,
        stem = linear("body.body.0", hidden + SIDE, width),
        blockNorm = norm("body.body.1.body.0", width),
        blockFirst = linear("body.body.1.body.1", width, width),
        blockSecond = linear("body.body.1.body.4", width, width),
        finalNorm = norm("body.body.2", width),
        point = linear("point", width, HORIZONS.size),
        quantile = linear("quantile", width, HORIZONS.size * QUANTILES),
        event = linear("event", width, HORIZONS.size * 2),
    )
}

/**
 * Model inputs for the origin [t]. Nothing later than [t] is used.
 * Returns null when there is no reading within 450 s before [t].
 */
fun buildFeatures(readings: List<ForecastReading>, meals: List<ForecastMeal>, t: Long): Features? {
    val start = t - (STEPS - 1) * STEP_MS
    val past = readings.filter { it.ts <= t && it.ts >= start - TOLERANCE_MS && it.mgdl.isFinite() }
    var latest: ForecastReading? = null
    for (r in past) if (latest == null || r.ts > latest.ts) latest = r
    if (latest == null || t - latest.ts > TOLERANCE_MS) return null
    val now = latest.mgdl

    val sequence = (0 until STEPS).map { k ->
        val at = start + k * STEP_MS
        // Nearest reading; on an exact tie the earlier one wins.
        var best: ForecastReading? = null
        var bestGap = Long.MAX_VALUE
        for (r in past) {
            val gap = abs(r.ts - at)
            if (gap > TOLERANCE_MS) continue
            if (gap < bestGap || (gap == bestGap && r.ts < best!!.ts)) {
                best = r
                bestGap = gap
            }
        }
        var carbs = 0.0
        for (meal in meals) if (meal.ts > at - STEP_MS && meal.ts <= at) carbs += meal.carbs ?: 0.0
        doubleArrayOf(if (best != null) (best.mgdl - now) / 40 else 0.0, if (best != null) 1.0 else 0.0, carbs / 20)
    }

    val ofDay = Math.floorMod(t, DAY_MS)
    val hours = (ofDay / HOUR_MS).toDouble()
    val minutes = (ofDay % HOUR_MS / MIN_MS).toDouble() // seconds are dropped, as with getUTCMinutes()
    val angle = 2 * PI * (hours + minutes / 60) / 24
    val side = doubleArrayOf(
        (now - 130) / 50,
        sin(angle), cos(angle), sin(2 * angle), cos(2 * angle),
        *sequence.takeLast(5).map { it[0] }.toDoubleArray(), // t-60 .. t
    )
    return Features(now, sequence, side)
}

private fun apply(layer: Linear, x: DoubleArray): DoubleArray {
    val out = layer.bias.copyOf()
    val inputs = x.size
    for (i in out.indices) {
        var sum = out[i]
        val row = i * inputs
        for (j in 0 until inputs) sum += layer.weight[row + j] * x[j]
        out[i] = sum
    }
    return out
}

private fun sigmoid(x: Double) = 1 / (1 + exp(-x))

private fun runLstm(layer: LstmLayer, sequence: List<DoubleArray>): List<DoubleArray> {
    val size = layer.recurrent.bias.size / 4
    var h = DoubleArray(size)
    val c = DoubleArray(size)
    return sequence.map { x ->
        val fromInput = apply(layer.input, x)
        val fromState = apply(layer.recurrent, h)
        fun gate(g: Int, i: Int) = fromInput[g * size + i] + fromState[g * size + i]
        val next = DoubleArray(size)
        for (i in 0 until size) {
            c[i] = sigmoid(gate(1, i)) * c[i] + sigmoid(gate(0, i)) * tanh(gate(2, i))
            next[i] = sigmoid(gate(3, i)) * tanh(c[i])
        }
        h = next
        next
    }
}

// Chebyshev fit of erfc (Numerical Recipes), relative error below 1.2e-7.
// Kept identical to the web version so both give the same numbers.
private fun erf(x: Double): Double {
    val z = abs(x)
    val u = 1 / (1 + 0.5 * z)
    val poly = -1.26551223 + u * (1.00002368 + u * (0.37409196 + u * (0.09678418 + u * (-0.18628806 +
        u * (0.27886807 + u * (-1.13520398 + u * (1.48851587 + u * (-0.82215223 + u * 0.17087277))))))))
    val tail = u * exp(-z * z + poly)
    return if (x >= 0) 1 - tail else tail - 1
}

private val SQRT2 = sqrt(2.0)

private fun gelu(x: Double) = 0.5 * x * (1 + erf(x / SQRT2))

private fun layerNorm(norm: Linear, x: DoubleArray): DoubleArray {
    val mean = x.fold(0.0) { a, b -> a + b } / x.size
    val variance = x.fold(0.0) { a, b -> a + (b - mean) * (b - mean) } / x.size
    val inverse = 1 / sqrt(variance + LAYER_NORM_EPS)
    return DoubleArray(x.size) { i -> (x[i] - mean) * inverse * norm.weight[i] + norm.bias[i] }
}

fun forecast(model: ForecastModel, readings: List<ForecastReading>, meals: List<ForecastMeal>, t: Long): Forecast? =
    evaluate(model, readings, meals, t)?.forecast

/** The network's 30-minute outputs before calibration and thresholds. */
class NetworkOutput(
    val point: Double, // change from the current reading, mg/dL
    val q10: Double, // as point
    val q90: Double,
    val rise: Double, // log-odds
    val fall: Double,
)

/** [forecast] together with the inputs and raw outputs that the stack combines. */
class Evaluation(val features: Features, val network: NetworkOutput, val forecast: Forecast)

fun evaluate(model: ForecastModel, readings: List<ForecastReading>, meals: List<ForecastMeal>, t: Long): Evaluation? {
    val features = buildFeatures(readings, meals, t) ?: return null

    var sequence = features.sequence
    for (layer in model.lstm) sequence = runLstm(layer, sequence)
    val last = sequence.last()

    val stem = apply(model.stem, last + features.side)
    val inner = apply(model.blockFirst, layerNorm(model.blockNorm, stem)).map(::gelu).toDoubleArray()
    val residual = apply(model.blockSecond, inner)
    val state = layerNorm(model.finalNorm, DoubleArray(stem.size) { stem[it] + residual[it] }).map(::gelu).toDoubleArray()

    val now = features.now
    val change = apply(model.point, state)
    val point = change.map { now + it * model.scale }
    val quantile = apply(model.quantile, state)
    val low = point.mapIndexed { h, p -> minOf(p, now + quantile[h * QUANTILES] * model.scale - model.calibration[h]) }
    val high = point.mapIndexed { h, p -> maxOf(p, now + quantile[h * QUANTILES + QUANTILES - 1] * model.scale + model.calibration[h]) }

    val event = apply(model.event, state) // 3 horizons x [rise, fall]; index 0 is 30 min
    val rise = event[0] - model.rise
    val fall = event[1] - model.fall
    val trend = when {
        rise > 0 && rise >= fall -> Trend.RISING
        fall > 0 -> Trend.FALLING
        else -> Trend.FLAT
    }
    val network = NetworkOutput(
        point = change[0] * model.scale, // index 0 is 30 min
        q10 = quantile[0] * model.scale,
        q90 = quantile[QUANTILES - 1] * model.scale,
        rise = event[0],
        fall = event[1],
    )
    return Evaluation(features, network, Forecast(t, point, low, high, trend))
}

/** One forecast horizon, for display. */
data class HorizonValue(val minutes: Int, val point: Double, val low: Double, val high: Double)

enum class PredictionKind { BASE, MEAL }

/** A forecast from either model, horizons sorted by minutes. */
data class Prediction(val kind: PredictionKind, val trend: Trend, val horizons: List<HorizonValue>)

fun Forecast.toPrediction() = Prediction(
    PredictionKind.BASE, trend,
    HORIZONS.mapIndexed { h, minutes -> HorizonValue(minutes, point[h], low[h], high[h]) }.sortedBy { it.minutes },
)

/**
 * The post-meal model when it applies (a meal in the last two hours and [preferMeal]),
 * otherwise the base model, at 30 minutes the [stack] if given. Same choice as the
 * web server's `predict` (src/personal.ts).
 */
fun predict(
    model: ForecastModel,
    mealModel: MealModel?,
    preferMeal: Boolean,
    readings: List<ForecastReading>,
    meals: List<ForecastMeal>,
    t: Long,
    stack: Stack? = null,
): Prediction? {
    val made = evaluate(model, readings, meals, t) ?: return null
    if (preferMeal && mealModel != null) mealForecast(mealModel, model, readings, meals, t, made.forecast)?.let { return it }
    val stacked = stack?.let { combine(it, made.network, made.features) } ?: return made.forecast.toPrediction()
    val now = made.features.now
    val b = made.forecast
    return Prediction(
        PredictionKind.BASE,
        stacked.trend,
        HORIZONS.mapIndexed { h, minutes ->
            if (minutes == STACK_HORIZON) HorizonValue(minutes, now + stacked.change, now + stacked.low, now + stacked.high)
            else HorizonValue(minutes, b.point[h], b.low[h], b.high[h])
        }.sortedBy { it.minutes },
    )
}

/** Local wall-clock time encoded as UTC, the time base the model was trained on. */
fun wallClock(ts: Long, zone: ZoneId): Long = ts + zone.rules.getOffset(Instant.ofEpochMilli(ts)).totalSeconds * 1000L
