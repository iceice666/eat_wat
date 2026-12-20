package app.eatwat.core

import org.json.JSONArray
import org.json.JSONObject

// Replay of a fixed recording for the forecast demo. Port of the web server's
// /api/demo/meta and /api/demo/state. Timestamps are local wall-clock time
// encoded as UTC, as in replay.json.

/** replay.json: readings and meals of one recording, sorted by time. */
class Recording(val source: String, val readings: List<ForecastReading>, val meals: List<ForecastMeal>)

fun loadRecording(file: JSONObject): Recording {
    fun bad(what: String): Nothing = throw ModelFormatException("replay.json: $what")
    fun pairs(key: String): List<Pair<Long, Double?>> {
        val a = file.optJSONArray(key) ?: bad("missing $key")
        return (0 until a.length()).map { i ->
            val row = a.optJSONArray(i) ?: bad("$key[$i] is not [time, value]")
            val ts = (row.opt(0) as? Number)?.toLong() ?: bad("$key[$i] has no time")
            ts to (row.opt(1) as? Number)?.toDouble()
        }
    }
    val readings = pairs("readings").mapNotNull { (ts, v) -> v?.takeIf { it.isFinite() }?.let { ForecastReading(ts, it) } }.sortedBy { it.ts }
    if (readings.isEmpty()) bad("no readings")
    return Recording(
        source = file.optString("source", ""),
        readings = readings,
        meals = pairs("meals").map { (ts, carbs) -> ForecastMeal(ts, carbs) }.sortedBy { it.ts },
    )
}

/** True when the JSON looks like replay.json rather than a model file. */
fun isRecording(file: JSONObject): Boolean = file.opt("readings") is JSONArray

/** Where the replay starts: 20 minutes into the first meal that has a full day of history and 90 minutes after it. */
fun replayStart(rec: Recording): Long {
    val first = rec.readings.first().ts
    val last = rec.readings.last().ts
    val meal = rec.meals.firstOrNull { it.ts >= first + DAY_MS && it.ts + 90 * MIN_MS <= last }
    return meal?.let { it.ts + 20 * MIN_MS } ?: last
}

/** A meal typed into the demo. Nothing is stored. */
data class TypedMeal(val ts: Long, val carbs: Double)

class ReplayState(
    val t: Long, // the origin: the latest reading at or before the requested time
    val next: Long?, // the reading after the origin, for playing
    val readings: List<ForecastReading>, // the 3 hours up to t
    val meals: List<ForecastMeal>, // recorded meals in the same 3 hours
    val typed: TypedMeal?,
    val forecast: Prediction?,
    val without: Prediction?, // the forecast without the typed meal, when there is one
    val actual: List<ForecastReading>, // what really happened in the 2 hours after t
)

/** [model] is null when the app cannot evaluate the model kind: only readings are shown. */
fun replayState(
    rec: Recording,
    model: ForecastModel?,
    mealModel: MealModel?,
    asked: Long,
    eat: TypedMeal?,
    preferMeal: Boolean,
): ReplayState {
    val readings = rec.readings
    var i = readings.size - 1
    while (i > 0 && readings[i].ts > asked) i--
    val t = readings[i].ts
    val from = t - 180 * MIN_MS
    val typed = eat?.takeIf { it.ts <= t && it.ts > t - 180 * MIN_MS && it.carbs in 0.0..500.0 }
    fun run(eaten: List<ForecastMeal>) = model?.let { predict(it, mealModel, preferMeal, readings, eaten, t) }
    val eaten = if (typed != null) (rec.meals + ForecastMeal(typed.ts, typed.carbs)).sortedBy { it.ts } else rec.meals
    return ReplayState(
        t = t,
        next = readings.getOrNull(i + 1)?.ts,
        readings = readings.filter { it.ts in from..t },
        meals = rec.meals.filter { it.ts in from..t },
        typed = typed,
        forecast = run(eaten),
        without = if (typed != null) run(rec.meals) else null,
        actual = readings.filter { it.ts > t && it.ts <= t + 120 * MIN_MS },
    )
}
