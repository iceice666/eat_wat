package app.eatwat.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

// Post-meal tree model (15 to 120 minutes), used while the last meal is under two
// hours old. Inputs are the LSTM's features and outputs plus meal timing and
// carbohydrate; the layout matches GlucoGuard scripts/export_q3_meal_demo.py.
// Port of the web version (src/mealmodel.ts).

private const val ACTIVE_MINUTES = 120
private const val TREND_STEP = 15.0 // mg/dL change at 30 minutes shown as rising or falling

/** Length of the input row built by [mealFeatures]: side features, meal timing and carbs, curve shape, LSTM changes. */
const val MEAL_FEATURES = 10 + 7 + 3

/** Arrays indexed by node. `f` is the feature index, -1 for a leaf; `t` is the threshold, or the leaf value. */
class Tree(val f: IntArray, val t: DoubleArray, val l: IntArray, val r: IntArray)

class MealHorizon(val minutes: Int, val base: Double, val low: Double, val high: Double, val trees: List<Tree>)

class MealModel(val features: Int, val gain: Double, val horizons: List<MealHorizon>)

fun loadMealModel(file: JSONObject): MealModel {
    fun bad(): Nothing = throw ModelFormatException("meal.json: unsupported format")
    if ((file.opt("version") as? Number)?.toDouble() != 1.0 || file.opt("kind") != "trees") bad()
    val horizons = file.optJSONArray("horizons")
    if (horizons == null || horizons.length() == 0) bad()
    val features = file.optInt("features", -1)
    if (features != MEAL_FEATURES) throw ModelFormatException("meal.json: expects $features features, this app builds $MEAL_FEATURES")

    fun num(o: JSONObject, key: String): Double = (o.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: bad()
    fun ints(a: JSONArray?): IntArray = a?.let { IntArray(it.length()) { i -> (it.opt(i) as? Number)?.toInt() ?: bad() } } ?: bad()
    fun doubles(a: JSONArray?): DoubleArray =
        a?.let { DoubleArray(it.length()) { i -> (it.opt(i) as? Number)?.toDouble()?.takeIf { v -> v.isFinite() } ?: bad() } } ?: bad()

    return MealModel(
        features = features,
        gain = num(file, "gain"),
        horizons = (0 until horizons.length()).map { i ->
            val h = horizons.optJSONObject(i) ?: bad()
            val trees = h.optJSONArray("trees") ?: bad()
            MealHorizon(
                minutes = h.optInt("minutes", -1).takeIf { it > 0 } ?: bad(),
                base = num(h, "base"), low = num(h, "low"), high = num(h, "high"),
                trees = (0 until trees.length()).map { j ->
                    val o = trees.optJSONObject(j) ?: bad()
                    val tree = Tree(ints(o.optJSONArray("f")), doubles(o.optJSONArray("t")), ints(o.optJSONArray("l")), ints(o.optJSONArray("r")))
                    val n = tree.f.size
                    if (n == 0 || tree.t.size != n || tree.l.size != n || tree.r.size != n) bad()
                    for (k in 0 until n) if (tree.f[k] >= 0 && (tree.f[k] >= features || tree.l[k] !in 0 until n || tree.r[k] !in 0 until n)) bad()
                    tree
                },
            )
        },
    )
}

class MealInput(val now: Double, val x: DoubleArray)

/** The model's input row at [t], or null without a reading or a meal in the last two hours. */
fun mealFeatures(
    base: ForecastModel,
    readings: List<ForecastReading>,
    meals: List<ForecastMeal>,
    t: Long,
    network: Forecast? = null, // the base forecast at t, if already computed
): MealInput? {
    val past = meals.filter { it.ts <= t }
    val lastMeal = past.maxOfOrNull { it.ts } ?: return null
    val since = (t - lastMeal).toDouble() / MIN_MS
    if (!(since < ACTIVE_MINUTES)) return null
    val features = buildFeatures(readings, meals, t) ?: return null
    val net = network ?: forecast(base, readings, meals, t) ?: return null

    fun carbs(from: Int, to: Int) =
        past.fold(0.0) { sum, m -> if (m.ts > t - to * MIN_MS && m.ts <= t - from * MIN_MS) sum + (m.carbs ?: 0.0) else sum }
    val relative = features.sequence.map { it[0] }
    val mean = relative.fold(0.0) { a, b -> a + b } / relative.size
    val std = sqrt(relative.fold(0.0) { a, b -> a + (b - mean) * (b - mean) } / relative.size)

    return MealInput(
        features.now,
        doubleArrayOf(
            *features.side,
            since,
            carbs(0, 30),
            carbs(30, 120),
            mean,
            std,
            relative.min(),
            relative.max(),
            *HORIZONS.indices.map { h -> net.point[h] - features.now }.toDoubleArray(),
        ),
    )
}

fun evaluateTrees(model: MealModel, x: DoubleArray): List<Double> {
    require(x.size == model.features) { "meal.json expects ${model.features} features, got ${x.size}" }
    return model.horizons.map { h ->
        var sum = h.base
        for (tree in h.trees) {
            var i = 0
            var steps = 0 // a well-formed tree reaches a leaf in fewer steps than it has nodes
            while (tree.f[i] >= 0) {
                check(++steps <= tree.f.size) { "meal.json: a tree has a loop" }
                i = if (x[tree.f[i]] <= tree.t[i]) tree.l[i] else tree.r[i]
            }
            sum += tree.t[i]
        }
        sum * model.gain
    }
}

fun mealForecast(
    model: MealModel,
    base: ForecastModel,
    readings: List<ForecastReading>,
    meals: List<ForecastMeal>,
    t: Long,
    network: Forecast? = null,
): Prediction? {
    val input = mealFeatures(base, readings, meals, t, network) ?: return null
    val change = evaluateTrees(model, input.x)
    val horizons = model.horizons.mapIndexed { i, h ->
        HorizonValue(h.minutes, input.now + change[i], input.now + change[i] + h.low, input.now + change[i] + h.high)
    }
    val early = model.horizons.indexOfFirst { it.minutes == 30 }.let { if (it >= 0) change[it] else 0.0 }
    val trend = when {
        early > TREND_STEP -> Trend.RISING
        early < -TREND_STEP -> Trend.FALLING
        else -> Trend.FLAT
    }
    return Prediction(PredictionKind.MEAL, trend, horizons.sortedBy { it.minutes })
}
