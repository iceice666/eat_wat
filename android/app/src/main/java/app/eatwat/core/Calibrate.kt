package app.eatwat.core

import java.time.Instant
import java.time.ZoneId
import java.util.WeakHashMap

// Personal error correction of the trend model: the next point forecast is moved
// by the user's own past errors (actual − predicted) from the same 6-hour part of
// the local day, shrunk towards zero: sum / (count + k). Evaluated offline in
// GlucoGuard (scripts/eval_q3_app_calib.py), and checked again on the 30-minute
// stack; the post-meal model is not corrected.
// Port of the web version (src/calibrate.ts).

const val CALIB_SPACING = 15 * MIN_MS // at most one past forecast per slot, the spacing k stands for
const val CALIB_K = 48 // 720 / 15
/** Only errors known in the last 3 days count, so the work does not grow with the history. */
const val CALIB_WINDOW = 3 * DAY_MS
private const val MATCH_MS = 450_000L // 7.5 minutes
private const val BLOCK_HOURS = 6
private const val MAX_CACHED = 5000

/** [origin]: when the forecast was made; [known]: time of the reading that answered it; [value]: actual − predicted, mg/dL. */
data class Residual(val origin: Long, val known: Long, val value: Double)

private fun block(ts: Long, zone: ZoneId): Int = Instant.ofEpochMilli(ts).atZone(zone).hour / BLOCK_HOURS

/** The correction for a forecast made at [t]; 0 without any usable error. */
fun offsetFrom(residuals: List<Residual>, t: Long, zone: ZoneId): Double {
    val part = block(t, zone)
    var sum = 0.0
    var count = 0
    for (r in residuals) {
        if (r.known > t || r.known <= t - CALIB_WINDOW || block(r.origin, zone) != part) continue
        sum += r.value
        count++
    }
    return if (count > 0) sum / (count + CALIB_K) else 0.0
}

/** The uncorrected trend model at a past origin: point by horizon minutes, or null. */
typealias PastForecast = (history: List<ForecastReading>, eaten: List<ForecastMeal>, t: Long) -> Map<Int, Double>?

// Past forecasts are slow to recompute. `inputs` detects readings or meals changed since;
// `checked` is the rows list they were last compared with, so one call compares once.
private class Past(val inputs: String, var checked: List<ForecastReading>, val points: Map<Int, Double>?)

private val cache = WeakHashMap<Any, LinkedHashMap<Long, Past>>()

/** First index whose time is not before [ts]. */
private fun lowerBound(rows: List<ForecastReading>, ts: Long): Int {
    var low = 0
    var high = rows.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (rows[mid].ts < ts) low = mid + 1 else high = mid
    }
    return low
}

/**
 * The past errors usable at [t], by horizon minutes. [rows] (sorted by time) and
 * [meals] must reach [history] further back than the oldest origin used, which is
 * about CALIB_WINDOW before [t]; neither list may be changed afterwards. Nothing
 * timed after [t] is used. [predictor] is the loaded model or stack behind [past];
 * cached forecasts belong to it. [zone] gives the part of the day.
 */
fun pastResiduals(
    predictor: Any,
    rows: List<ForecastReading>,
    meals: List<ForecastMeal>,
    t: Long,
    history: Long,
    zone: ZoneId,
    past: PastForecast,
    usable: (Double) -> Boolean,
): Map<Int, List<Residual>> = synchronized(cache) {
    val done = cache.getOrPut(predictor) { LinkedHashMap() }
    val residuals = HORIZONS.associateWith { mutableListOf<Residual>() }
    val part = block(t, zone)
    val oldest = t - CALIB_WINDOW - HORIZONS.max() * MIN_MS - MATCH_MS
    var slot = Long.MIN_VALUE
    var i = lowerBound(rows, oldest - CALIB_SPACING)
    while (i < rows.size && rows[i].ts < t) {
        val p = rows[i].ts
        val mgdl = rows[i].mgdl
        val index = i++
        val here = Math.floorDiv(p, CALIB_SPACING)
        if (here == slot) continue
        slot = here
        if (p < oldest || block(p, zone) != part || !usable(mgdl)) continue

        val answers = mutableListOf<Pair<Int, ForecastReading>>()
        for (minutes in HORIZONS) {
            val x = p + minutes * MIN_MS
            var best: ForecastReading? = null // on a tie the earlier reading wins
            var j = maxOf(index + 1, lowerBound(rows, x - MATCH_MS))
            while (j < rows.size) {
                val r = rows[j++]
                if (r.ts > t || r.ts > x + MATCH_MS) break
                if (best == null || Math.abs(r.ts - x) < Math.abs(best.ts - x)) best = r
            }
            if (best != null && best.ts > t - CALIB_WINDOW && usable(best.mgdl)) answers += minutes to best
        }
        if (answers.isEmpty()) continue

        var entry = done[p]
        if (entry == null || entry.checked !== rows) {
            val seen = rows.subList(lowerBound(rows, p - history), index + 1)
            val eaten = meals.filter { it.ts >= p - history && it.ts <= p }
            val inputs = seen.joinToString(",") { "${it.ts}:${it.mgdl}" } + "|" + eaten.joinToString(",") { "${it.ts}:${it.carbs}" }
            if (entry != null && entry.inputs == inputs) entry.checked = rows
            else {
                entry = Past(inputs, rows, past(seen.toList(), eaten, p))
                done[p] = entry
                if (done.size > MAX_CACHED) done.remove(done.keys.first())
            }
        }
        for ((minutes, actual) in answers) {
            val point = entry.points?.get(minutes) ?: continue
            residuals.getValue(minutes) += Residual(p, actual.ts, actual.mgdl - point)
        }
    }
    residuals
}
