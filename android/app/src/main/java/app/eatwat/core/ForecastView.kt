package app.eatwat.core

// What the daily view shows for a forecast, a tried-out meal and the look-back.
// No UI code, so it can be tested. Port of the web version (public/forecast-view.js).

private const val PAST_SHOWN = 180 * MIN_MS // history shown in the zoomed chart

/** A point of a line, and of its interval when [low] and [high] are given. */
data class ViewPoint(val x: Long, val y: Double, val low: Double = y, val high: Double = y)

/** [reason] is set when there is no forecast; then only [t] is filled. */
data class ForecastView(
    val reason: String?,
    val t: Long?,
    val mgdl: Double = 0.0,
    val trend: Trend = Trend.FLAT,
    val kind: PredictionKind = PredictionKind.BASE,
    val head: HorizonValue? = null, // the 30-minute value, or the first one
    val horizons: List<HorizonValue> = emptyList(),
    val line: List<ViewPoint> = emptyList(), // from the latest reading through each horizon, with the interval
    val past: List<ForecastReading> = emptyList(),
    val window: Pair<Long, Long> = 0L to 0L, // x range of the zoomed chart
)

/** Null shows nothing (no model); otherwise a forecast or the reason there is none. */
fun forecastView(f: PersonalForecast?): ForecastView? {
    if (f == null || f.reason == NO_MODEL) return null
    val last = f.readings.lastOrNull()
    val horizons = f.forecast?.horizons.orEmpty()
    if (horizons.isEmpty() || last == null || f.t == null) return ForecastView(f.reason ?: "目前沒有預測", f.t)
    val t = f.t
    val at = { h: HorizonValue -> t + h.minutes * MIN_MS }
    val end = at(horizons.last()) + 5 * MIN_MS
    return ForecastView(
        reason = null,
        t = t,
        mgdl = last.mgdl,
        trend = f.forecast!!.trend,
        kind = f.forecast.kind,
        head = horizons.firstOrNull { it.minutes == 30 } ?: horizons.first(),
        horizons = horizons,
        line = listOf(ViewPoint(t, last.mgdl)) + horizons.map { ViewPoint(at(it), it.point, it.low, it.high) },
        past = f.readings,
        window = t - PAST_SHOWN to end,
    )
}

private const val NEAR_PAST = 15 * MIN_MS
private const val NEAR_AHEAD = 5 * MIN_MS // the forecast accepts no later meal

/** Whether a meal at [ts] is close enough to [now] to be tried out. */
fun isNearNow(ts: Long, now: Long) = ts >= now - NEAR_PAST && ts <= now + NEAR_AHEAD

/** [rise] is to the highest forecast point; [extra] is that point minus the highest one without the meal. */
data class TryView(
    val reason: String?,
    val t: Long = 0,
    val mgdl: Int = 0,
    val peak: Int = 0,
    val rise: Int = 0,
    val minutes: Int = 0, // when the peak is reached, after t
    val extra: Int = 0,
    val reach: Int = 0, // the last horizon, minutes
    val past: List<ForecastReading> = emptyList(),
    val line: List<ViewPoint> = emptyList(),
    val without: List<ViewPoint> = emptyList(),
)

/** What a tried-out meal does: null (nothing to show), a reason, or the two curves. */
fun tryView(f: PersonalForecast?): TryView? {
    if (f == null || f.reason == NO_MODEL) return null
    val last = f.readings.lastOrNull()
    val eat = f.forecast?.horizons.orEmpty()
    val skip = f.without?.horizons.orEmpty()
    if (f.typed == null || eat.isEmpty() || skip.isEmpty() || last == null || f.t == null) return TryView(f.reason ?: "目前無法試算")
    val t = f.t
    fun top(hs: List<HorizonValue>) = hs.reduce { a, b -> if (b.point > a.point) b else a }
    fun curve(hs: List<HorizonValue>) = listOf(ViewPoint(t, last.mgdl)) + hs.map { ViewPoint(t + it.minutes * MIN_MS, it.point) }
    val peak = top(eat)
    // Rounded first, so the numbers on screen add up.
    val now = jsRound(last.mgdl)
    val high = jsRound(peak.point)
    return TryView(
        reason = null,
        t = t,
        mgdl = now,
        peak = high,
        rise = high - now,
        minutes = peak.minutes,
        extra = high - jsRound(top(skip).point),
        reach = eat.last().minutes,
        past = f.readings,
        line = curve(eat),
        without = curve(skip),
    )
}

/** The day's readings plus the model's recent history (which may start before midnight). */
fun mergeReadings(day: List<ForecastReading>, recent: List<ForecastReading>): List<ForecastReading> =
    (recent + day).associateBy { it.ts }.values.sortedBy { it.ts }

/** [better] is how much smaller the error is than guessing "no change" (negative: larger). */
data class ReviewView(
    val reason: String?,
    val count: Int = 0,
    val mae: Double = 0.0,
    val hold: Double = 0.0,
    val better: Double = 0.0,
    val inside: Int = 0, // percent
    val line: List<ViewPoint> = emptyList(),
)

/** The day's look-back: null (nothing to show), a reason when nothing can be compared, or the errors and the line. */
fun reviewView(r: Review?): ReviewView? {
    if (r == null || r.reason == NO_MODEL || r.origins == 0) return null
    if (r.count == 0) {
        r.reason?.let { return ReviewView(it) }
        return ReviewView(
            if (r.points.isNotEmpty()) "還沒有 30 分鐘後的讀值可以比較"
            else "這天沒有可重算的預測（每個時間點之前 12 小時需有一半以上時段有讀值）",
        )
    }
    // Rounded first, so the numbers on screen add up.
    fun tenth(v: Double) = Math.floor(v * 10 + 0.5) / 10
    val mae = tenth(r.mae!!)
    val hold = tenth(r.holdMae!!)
    return ReviewView(
        reason = null,
        count = r.count,
        mae = mae,
        hold = hold,
        better = tenth(hold - mae),
        inside = jsRound(r.inside!! * 100),
        line = r.points.map { ViewPoint(it.x, it.point, it.low, it.high) },
    )
}

private fun jsRound(v: Double): Int = Math.floor(v + 0.5).toInt()
