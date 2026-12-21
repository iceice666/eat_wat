package app.eatwat.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToLong

// Forecast from the user's own readings and meals. Nothing is written to the database.
// Port of the web version (src/personal.ts): the same checks, reasons and numbers.
// All times are real UTC epoch ms; the models read local wall-clock time, so values
// are shifted into [zone] just before they reach a model.

private const val WINDOW = 12 * HOUR_MS // history read by the model
private const val SHOWN = 180 * MIN_MS // history returned for the chart
private const val AHEAD = 120 * MIN_MS // later readings returned when looking back
private const val STALE_AFTER = 30 * MIN_MS
private const val MIN_COVERAGE = 0.5
private const val CLOCK_SLACK = 5 * MIN_MS // a clock may run a little ahead
const val REVIEW_AHEAD = 30 // minutes: the forecast that is compared with what happened
private const val MATCH = 450_000L // how far the compared reading may be from the forecast time
private const val FUTURE = 10 * MIN_MS // a synced reading further ahead than this means the times are wrong
// How far before an origin the past errors of the correction need readings and meals.
private const val LOOKBACK = CALIB_WINDOW + WINDOW + 2 * HOUR_MS
// The sensor measures 40 to 500 mg/dL; a value at either end only says "beyond this".
const val SENSOR_LOW = 40.0
const val SENSOR_HIGH = 500.0
/**
 * Grams assumed for a logged meal without carbs. Offline, with held-out subjects,
 * a flat 30 g had a smaller error after meals than 0 g.
 */
const val UNKNOWN_CARBS = 30.0

const val NO_MODEL = "沒有可用的預測模型"

private fun saturated(mgdl: Double) = mgdl <= SENSOR_LOW || mgdl >= SENSOR_HIGH

/** What the forecast reads from the database. Ranges include both ends; lists are sorted by time. */
interface ForecastStore {
    fun readings(from: Long, to: Long): List<ForecastReading>
    fun meals(from: Long, to: Long): List<ForecastMeal>
    fun latestReading(upTo: Long = Long.MAX_VALUE): ForecastReading?
    /** The newest reading that came from LibreLinkUp, however far ahead its time is. */
    fun latestSynced(): ForecastReading?
    fun nextReading(after: Long): ForecastReading?
}

/** [stack] replaces the 30-minute output of [model] outside the post-meal model. */
class Models(val model: ForecastModel?, val mealModel: MealModel?, val stack: Stack? = null)

private val NO_MODELS = Models(null, null)

/**
 * Why synced times cannot be trusted, or null. Readings ahead of the clock mean
 * the timestamps were read in the wrong zone, so earlier ones are shifted too.
 * CSV rows are converted with the phone's zone and are not judged here.
 */
private fun timeProblem(store: ForecastStore, now: Long): String? {
    val ahead = (store.latestSynced()?.ts ?: now) - now
    if (ahead <= FUTURE) return null
    val amount = if (ahead < 50 * MIN_MS) " ${jsRoundL(ahead.toDouble() / MIN_MS)} 分鐘" else "約 ${jsRoundL(ahead.toDouble() / HOUR_MS)} 小時"
    return "讀值時間比現在晚$amount，時間可能解析錯誤，不顯示預測"
}

/** Added to the stale reason when the age is close to whole hours, as a zone error would be. */
private fun offsetHint(age: Long): String {
    val hours = jsRoundL(age.toDouble() / HOUR_MS)
    return if (hours >= 1 && abs(age - hours * HOUR_MS) < 8 * MIN_MS) "（約 $hours 小時前，可能是感測器斷線或時間偏移）" else ""
}

private fun jsRoundL(v: Double): Long = Math.floor(v + 0.5).roundToLong()

private class At(val coverage: Double?, val forecast: Prediction?, val run: (List<ForecastMeal>) -> Prediction?)

/**
 * The forecast at the origin [t], from the readings of the 12 hours up to [t] and
 * the given meals (those after [t] count as eaten at [t]).
 */
private fun forecastAt(models: Models, history: List<ForecastReading>, eaten: List<ForecastMeal>, t: Long, preferMeal: Boolean, zone: ZoneId): At {
    // One offset for all values keeps the intervals unchanged.
    val shift = zone.rules.getOffset(Instant.ofEpochMilli(t)).totalSeconds * 1000L
    val readings = history.map { ForecastReading(it.ts + shift, it.mgdl) }
    val features = buildFeatures(readings, emptyList(), t + shift)
    // Share of the past 12 hours with a reading.
    val coverage = features?.let { f -> f.sequence.count { it[1] != 0.0 }.toDouble() / f.sequence.size }
    val model = models.model
    val usable = model != null && coverage != null && coverage >= MIN_COVERAGE
    val run = { meals: List<ForecastMeal> ->
        if (!usable) null
        else predict(
            model, models.mealModel, preferMeal, readings,
            meals.map { ForecastMeal(minOf(it.ts, t) + shift, it.carbs ?: UNKNOWN_CARBS) },
            t + shift, models.stack,
        )
    }
    return At(coverage, run(eaten), run)
}

/** Moves a trend-model forecast by the user's past errors; returns any other forecast as it is. */
private typealias Correction = (Prediction?) -> Prediction?

/**
 * The personal error correction for forecasts made at [t]: a trend-model forecast
 * and its interval move by the user's own past errors; the post-meal model's
 * output is returned as it is. [rows] and [meals] reach LOOKBACK before [t].
 */
private fun calibrator(models: Models, rows: List<ForecastReading>, meals: List<ForecastMeal>, t: Long, zone: ZoneId): Correction {
    // Past errors are those of the same predictor that is being corrected.
    val uncorrected = Models(models.model, null, models.stack)
    var offsets: Map<Int, Double>? = null
    return correct@{ made ->
        if (made?.kind != PredictionKind.BASE) return@correct made
        val by = offsets ?: pastResiduals(
            models.stack ?: models.model!!, rows, meals, t, WINDOW, zone,
            { history, eaten, p ->
                forecastAt(uncorrected, history, eaten, p, false, zone).forecast?.horizons?.associate { it.minutes to it.point }
            },
            { !saturated(it) },
        ).mapValues { (_, residuals) -> offsetFrom(residuals, t, zone) }.also { offsets = it }
        made.copy(horizons = made.horizons.map { h -> (by[h.minutes] ?: 0.0).let { HorizonValue(h.minutes, h.point + it, h.low + it, h.high + it) } })
    }
}

/** [typed]: a meal being tried out, not stored. */
data class PersonalForecast(
    val t: Long?, // the origin: the latest reading at or before the asked time
    val next: Long?, // the reading after t
    val readings: List<ForecastReading>, // the last 3 hours up to t
    val meals: List<ForecastMeal>,
    val typed: ForecastMeal?,
    val forecast: Prediction?,
    val without: Prediction?, // with the tried-out meal as 0 g
    val actual: List<ForecastReading>, // readings in the 2 hours after t
    val reason: String?, // why there is no forecast
    val coverage: Double?, // share of the past 12 hours with a reading
)

/**
 * The origin `t` is the latest reading at or before [at] (default: now).
 * Meals eaten after `t` but by [at] count as eaten at `t`.
 */
fun personalForecast(
    store: ForecastStore,
    models: Models?,
    zone: ZoneId,
    at: Long? = null,
    typed: ForecastMeal? = null,
    preferMeal: Boolean = true,
    calibrate: Boolean = true,
    now: Long = System.currentTimeMillis(),
): PersonalForecast {
    // Reading keys are rounded to the minute, so the newest may be up to 30 s ahead.
    val asOf = at ?: maxOf(now, toMinute(now))
    val tried = typed?.takeIf { m ->
        val c = m.carbs
        m.ts > asOf - SHOWN && m.ts <= asOf + CLOCK_SLACK && c != null && c >= 0 && c <= 500
    }

    val t = store.latestReading(asOf)?.ts
    val end = t ?: asOf
    val history = store.readings(end - WINDOW, end)
    // Live, a meal just saved with a clock a little ahead counts too.
    val until = if (at == null) asOf + CLOCK_SLACK else asOf
    val eaten = store.meals(end - WINDOW, until)
    val here = t?.let { forecastAt(models ?: NO_MODELS, history, eaten, it, preferMeal, zone) }
    var state = PersonalForecast(
        t = t,
        next = t?.let { store.nextReading(it)?.ts },
        readings = history.filter { it.ts >= end - SHOWN },
        meals = eaten.filter { it.ts >= end - SHOWN },
        typed = tried,
        forecast = null,
        without = null,
        actual = t?.let { store.readings(it + 1, it + AHEAD) }.orEmpty(),
        reason = null,
        coverage = here?.coverage, // reported even without a model
    )
    fun none(reason: String) = state.copy(reason = reason)

    if (models?.model == null) return none(NO_MODEL)
    // No `t`: the latest reading up to now is not the latest one there is.
    timeProblem(store, now)?.let { return none(it).copy(t = null, next = null, actual = emptyList()) }
    if (t == null) return none("還沒有血糖讀值")
    if (asOf - t > STALE_AFTER) return none("最新讀值已超過 30 分鐘，不顯示預測${if (at == null) offsetHint(asOf - t) else ""}")
    val last = history.last().mgdl
    if (saturated(last)) {
        val edge = if (last <= SENSOR_LOW) "下限（${SENSOR_LOW.toInt()}" else "上限（${SENSOR_HIGH.toInt()}"
        return none("最新讀值已到感測器量測$edge mg/dL），實際值不明，不顯示預測")
    }
    val coverage = state.coverage
    if (coverage == null || coverage < MIN_COVERAGE) {
        return none("特徵不足：過去 12 小時只有 ${Math.floor((coverage ?: 0.0) * 100).toInt()}% 的時段有讀值，未達一半")
    }

    val run = here!!.run
    val correct: Correction =
        if (!calibrate) ({ made -> made })
        else calibrator(models, store.readings(t - LOOKBACK, t), store.meals(t - LOOKBACK, t), t, zone)
    state = state.copy(forecast = correct(if (tried != null) run(eaten + tried) else here.forecast))
    // Compared with a 0 g meal at the same time, so both curves come from the same model.
    if (tried != null) state = state.copy(without = correct(run(eaten + ForecastMeal(tried.ts, 0.0))))
    return state
}

data class ReviewPoint(
    val t: Long, // forecast origin: a reading time in the asked range
    val x: Long, // the forecast time, t + 30 minutes
    val mgdl: Double, // reading at t (the "no change" guess)
    val point: Double,
    val low: Double, // 80% interval
    val high: Double,
    val actual: Double?, // nearest reading within 7.5 minutes of x
)

data class Review(
    val reason: String?,
    val minutes: Int,
    val origins: Int, // readings in the range, with or without a forecast
    val count: Int, // points with an actual reading
    val mae: Double?,
    val holdMae: Double?,
    val inside: Double?, // share of the compared points within the interval
    val points: List<ReviewPoint>,
)

/**
 * The 30-minute forecast recomputed after the fact for one reading per 15 minutes
 * in [from, to], so dense data does not stall the phone; each from only the readings
 * and meals timed at or before it. A meal logged later with an earlier time is
 * included. Trend-model points carry the personal error correction as of t.
 */
fun reviewForecast(
    store: ForecastStore,
    models: Models?,
    from: Long,
    to: Long,
    zone: ZoneId,
    preferMeal: Boolean = true,
    calibrate: Boolean = true,
    now: Long = System.currentTimeMillis(),
): Review {
    val rows = store.readings(from - LOOKBACK, to + REVIEW_AHEAD * MIN_MS + MATCH)
    val meals = store.meals(from - LOOKBACK, to)
    val model = models?.model
    val wrongTime = if (model != null) timeProblem(store, now) else null
    val points = mutableListOf<ReviewPoint>()
    var origins = 0
    var start = 0 // first row inside the model's window
    var slot = Long.MIN_VALUE
    var i = 0
    while (i < rows.size && rows[i].ts <= to) {
        val index = i++
        val (t, mgdl) = rows[index]
        if (t < from) continue
        origins++
        if (Math.floorDiv(t, CALIB_SPACING) == slot) continue
        slot = Math.floorDiv(t, CALIB_SPACING)
        if (model == null || wrongTime != null || saturated(mgdl)) continue
        while (rows[start].ts < t - WINDOW) start++
        val eaten = meals.filter { it.ts >= t - WINDOW && it.ts <= t }
        var made = forecastAt(models, rows.subList(start, index + 1), eaten, t, preferMeal, zone).forecast
        if (calibrate) made = calibrator(models, rows, meals, t, zone)(made)
        val head = made?.horizons?.firstOrNull { it.minutes == REVIEW_AHEAD } ?: continue
        val x = t + REVIEW_AHEAD * MIN_MS
        var best: ForecastReading? = null // on a tie the earlier reading wins
        var j = index + 1
        while (j < rows.size && rows[j].ts <= x + MATCH) {
            val gap = abs(rows[j].ts - x)
            if (gap <= MATCH && (best == null || gap < abs(best.ts - x))) best = rows[j]
            j++
        }
        points += ReviewPoint(t, x, mgdl, head.point, head.low, head.high, best?.mgdl)
    }

    val compared = points.filter { it.actual != null }
    fun mean(value: (ReviewPoint) -> Double) = if (compared.isEmpty()) null else compared.sumOf(value) / compared.size
    return Review(
        reason = if (model != null) wrongTime else NO_MODEL,
        minutes = REVIEW_AHEAD,
        origins = origins,
        count = compared.size,
        mae = mean { abs(it.point - it.actual!!) },
        holdMae = mean { abs(it.mgdl - it.actual!!) },
        inside = mean { if (it.actual!! >= it.low && it.actual <= it.high) 1.0 else 0.0 },
        points = points,
    )
}
