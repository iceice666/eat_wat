package app.eatwat

import app.eatwat.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TreeMap

// Ports of the web version's test/personal.test.ts, test/stack.test.ts and
// test/food.test.ts. Fixtures are the same copies ForecastTest uses.

private fun resource(name: String) = PersonalTest::class.java.getResource("/forecast/$name")!!
private fun fixture(name: String) = JSONObject(resource(name).readText())

private val MODEL_SHA = MessageDigest.getInstance("SHA-256").digest(resource("model.json").readBytes()).joinToString("") { "%02x".format(it) }
private val model = loadModel(fixture("model.json"))
private val replay = loadRecording(fixture("replay.json"))
private val base = Models(model, null)

/** A constant change per horizon, so the meal model's answer is easy to tell apart. */
private val mealModel = MealModel(
    features = MEAL_FEATURES,
    gain = 1.0,
    horizons = listOf(15, 30, 60, 120).map { MealHorizon(it, it.toDouble(), -10.0, 10.0, emptyList()) },
)
private val withMeal = Models(model, mealModel)

/** An in-memory [ForecastStore]. */
class MemoryStore : ForecastStore {
    private val rows = TreeMap<Long, Pair<Double, String>>()
    private val meals = mutableListOf<Pair<Long, ForecastMeal>>()
    private var nextId = 1L

    fun upsert(ts: Long, mgdl: Double, source: String = "graph") { rows[ts] = mgdl to source }
    fun addMeal(ts: Long, carbs: Double?): Long = nextId++.also { meals += it to ForecastMeal(ts, carbs) }
    fun deleteMealsFrom(from: Long) { meals.removeAll { it.second.ts >= from } }

    override fun readings(from: Long, to: Long) =
        if (from > to) emptyList() else rows.subMap(from, true, to, true).map { (ts, v) -> ForecastReading(ts, v.first) }
    override fun meals(from: Long, to: Long) = meals.map { it.second }.filter { it.ts in from..to }.sortedBy { it.ts }
    override fun latestReading(upTo: Long) = rows.floorEntry(upTo)?.let { ForecastReading(it.key, it.value.first) }
    override fun latestSynced() = rows.entries.lastOrNull { it.value.second != "csv" }?.let { ForecastReading(it.key, it.value.first) }
    override fun nextReading(after: Long) = rows.higherEntry(after)?.let { ForecastReading(it.key, it.value.first) }
}

private const val MIN = MIN_MS
private val UTC: ZoneId = ZoneOffset.UTC
private val TAIPEI: ZoneId = ZoneId.of("Asia/Taipei")

/** The instant at which the clock in [zone] shows [wall] (wall-clock time encoded as UTC). */
private fun real(wall: Long, zone: ZoneId) =
    LocalDateTime.ofInstant(Instant.ofEpochMilli(wall), UTC).atZone(zone).toInstant().toEpochMilli()

private fun wallUtc(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).toInstant(ZoneOffset.UTC).toEpochMilli()

/** [count] readings, 15 minutes apart, ending at [t]. */
private fun steps(t: Long, count: Int) = MemoryStore().apply { repeat(count) { k -> upsert(t - k * 15 * MIN, 100.0 + k % 5) } }

/** The synthetic recording stored as real times in [zone], up to and including index [upTo]. */
private fun recorded(zone: ZoneId, upTo: Int = replay.readings.size - 1) = MemoryStore().apply {
    val end = replay.readings[upTo].ts
    replay.readings.take(upTo + 1).forEach { upsert(real(it.ts, zone), it.mgdl) }
    replay.meals.filter { it.ts <= end }.forEach { addMeal(real(it.ts, zone), it.carbs) }
}

private val T = real(wallUtc(2026, 1, 10, 18, 30), UTC)

private fun points(p: Prediction?) = p!!.horizons.map { it.point }

class PersonalTest {
    private fun sameAsReplay(index: Int, zone: ZoneId) {
        val wall = replay.readings[index].ts
        val at = real(wall, zone)
        val result = personalForecast(recorded(zone), base, zone, at = at, calibrate = false)
        val expected = forecast(model, replay.readings, replay.meals, wall)!!
        assertNull(result.reason)
        assertEquals(at, result.t)
        val f = result.forecast!!
        assertEquals(PredictionKind.BASE, f.kind)
        assertEquals(expected.trend, f.trend)
        assertEquals(listOf(15, 30, 60), f.horizons.map { it.minutes })
        assertEquals(expected.point[0], f.horizons[1].point, 1e-6) // 30 min is first in model order
        assertEquals(expected.low[1], f.horizons[0].low, 1e-6)
        assertEquals(expected.high[2], f.horizons[2].high, 1e-6)
    }

    @Test fun usesTheLocalWallClockAndReturnsRealTimes() {
        for (zone in listOf(UTC, TAIPEI)) for (index in listOf(200, 300, 400)) sameAsReplay(index, zone)
        val at = real(replay.readings[400].ts, UTC)
        val r = personalForecast(recorded(UTC), base, UTC, at = at)
        assertEquals(at, r.readings.last().ts)
        assertTrue(r.readings.all { it.ts >= at - 180 * MIN && it.ts <= at })
        assertEquals(real(replay.readings[401].ts, UTC), r.next)
        assertTrue(r.actual.isNotEmpty() && r.actual.all { it.ts > at && it.ts <= at + 120 * MIN })
        assertTrue(r.coverage!! >= 0.5)
    }

    @Test fun noModelOrNoReading() {
        for (models in listOf(null, Models(null, null))) {
            val r = personalForecast(steps(T, 48), models, UTC, at = T)
            assertNull(r.forecast)
            assertEquals(NO_MODEL, r.reason)
            assertEquals(T, r.t)
            assertTrue(r.readings.isNotEmpty())
        }
        val r = personalForecast(MemoryStore(), base, UTC, at = T)
        assertNull(r.t); assertNull(r.coverage); assertNull(r.next)
        assertTrue(r.reason!!.contains("沒有血糖讀值"))
    }

    @Test fun staleAfter30Minutes() {
        val store = steps(T, 48)
        assertNotNull(personalForecast(store, base, UTC, at = T + 30 * MIN).forecast)
        val stale = personalForecast(store, base, UTC, at = T + 30 * MIN + 1)
        assertNull(stale.forecast)
        assertTrue(stale.reason!!.contains("超過 30 分鐘"))
        assertEquals(T, stale.t)
        // Live, an age of whole hours hints at a time offset.
        val live = personalForecast(store, base, UTC, now = T + 2 * HOUR_MS)
        assertTrue(live.reason!!.contains("約 2 小時前"))
    }

    @Test fun halfOfThePast12HoursMustBeCovered() {
        val half = personalForecast(steps(T, 24), base, UTC, at = T)
        assertEquals(0.5, half.coverage!!, 0.0)
        assertNotNull(half.forecast)
        val less = personalForecast(steps(T, 23), base, UTC, at = T)
        assertEquals(23.0 / 48, less.coverage!!, 1e-12)
        assertNull(less.forecast)
        assertTrue(less.reason!!.contains("47%"))
    }

    @Test fun sensorEndsAndTimesAhead() {
        val low = steps(T, 48).apply { upsert(T, 40.0) }
        assertTrue(personalForecast(low, base, UTC, at = T).reason!!.contains("下限（40 mg/dL）"))
        val high = steps(T, 48).apply { upsert(T, 500.0) }
        assertTrue(personalForecast(high, base, UTC, at = T).reason!!.contains("上限（500 mg/dL）"))
        val ahead = steps(T, 48).apply { upsert(T + 2 * HOUR_MS, 100.0) }
        val r = personalForecast(ahead, base, UTC, now = T + 5 * MIN)
        assertTrue(r.reason!!.contains("約 2 小時"))
        assertNull(r.t)
        val csv = steps(T, 48).apply { upsert(T + 2 * HOUR_MS, 100.0, "csv") }
        assertNull(personalForecast(csv, base, UTC, at = T, now = T + 5 * MIN).reason)
    }

    @Test fun nothingAfterTheAskedTimeIsUsed() {
        val at = real(replay.readings[400].ts, UTC) + MIN
        val cut = personalForecast(recorded(UTC, 400), withMeal, UTC, at = at)
        val store = recorded(UTC, 400).apply { upsert(at + 1, 400.0); upsert(at + 5 * MIN, 40.0); addMeal(at + 1, 500.0) }
        val noisy = personalForecast(store, withMeal, UTC, at = at)
        assertEquals(cut.t, noisy.t)
        assertEquals(cut.forecast, noisy.forecast)
        assertEquals(cut.coverage, noisy.coverage)
        assertEquals(cut.readings, noisy.readings)
        assertEquals(cut.meals, noisy.meals)
    }

    @Test fun aMealAfterTheLatestReadingCountsAtThatReading() {
        val later = steps(T, 48).apply { addMeal(T + 4 * MIN, 60.0) }
        val onTime = steps(T, 48).apply { addMeal(T, 60.0) }
        for (models in listOf(base, withMeal)) {
            val r = personalForecast(later, models, UTC, at = T + 5 * MIN)
            assertEquals(listOf(ForecastMeal(T + 4 * MIN, 60.0)), r.meals)
            assertEquals(personalForecast(onTime, models, UTC, at = T + 5 * MIN).forecast, r.forecast)
        }
    }

    @Test fun theMealModelAppliesForTwoHours() {
        fun after(minutes: Int, preferMeal: Boolean = true): Prediction {
            val store = steps(T, 48).apply { addMeal(T - minutes * MIN, 45.0) }
            return personalForecast(store, withMeal, UTC, at = T, preferMeal = preferMeal).forecast!!
        }
        val recent = after(119)
        assertEquals(PredictionKind.MEAL, recent.kind)
        assertEquals(listOf(115.0, 130.0, 160.0, 220.0), points(recent)) // latest reading is 100
        assertEquals(PredictionKind.BASE, after(120).kind)
        assertEquals(PredictionKind.BASE, after(30, preferMeal = false).kind)
    }

    @Test fun aTriedOutMealIsShownBesideAZeroGramMeal() {
        val store = steps(T, 48)
        val at = T + 10 * MIN
        val plain = personalForecast(store, base, UTC, at = at)
        assertNull(plain.without)
        val typed = ForecastMeal(at, 80.0)
        val tried = personalForecast(store, base, UTC, at = at, typed = typed)
        assertEquals(typed, tried.typed)
        val stored = steps(T, 48).apply { addMeal(typed.ts, 0.0) }
        assertEquals(personalForecast(stored, base, UTC, at = at).forecast, tried.without)
        assertNotEquals(plain.forecast!!.horizons[1].point, tried.forecast!!.horizons[1].point, 0.0)
        val zero = personalForecast(store, withMeal, UTC, at = at, typed = ForecastMeal(typed.ts, 0.0))
        assertEquals(listOf(PredictionKind.MEAL, PredictionKind.MEAL), listOf(zero.forecast!!.kind, zero.without!!.kind))
        assertEquals(zero.forecast, zero.without)
        for (bad in listOf(ForecastMeal(T + 16 * MIN, 80.0), ForecastMeal(T - 180 * MIN, 80.0), ForecastMeal(T, 501.0), ForecastMeal(T, Double.NaN), ForecastMeal(T, null))) {
            assertNull(personalForecast(store, base, UTC, at = at, typed = bad).typed)
        }
    }

    @Test fun aMealWithoutCarbsIsForecastAs30Grams() {
        fun at(carbs: Double?) = points(personalForecast(steps(T, 60).apply { addMeal(T - 15 * MIN, carbs) }, base, UTC, at = T, calibrate = false).forecast)
        assertEquals(at(30.0), at(null))
        assertNotEquals(at(0.0), at(null))
    }

    @Test fun aMealFromAClockAheadCountsLive() {
        val now = T + MIN
        val store = steps(T, 60).apply { addMeal(now + 3 * MIN, 40.0) }
        assertEquals(PredictionKind.MEAL, personalForecast(store, withMeal, UTC, now = now).forecast!!.kind)
        assertEquals(PredictionKind.BASE, personalForecast(store, withMeal, UTC, at = now, now = now).forecast!!.kind)
    }
}

class ReviewTest {
    private val end = real(replay.readings[400].ts, UTC)
    private val from = end - 12 * HOUR_MS

    @Test fun eachPointIsTheForecastThatTimeWouldHaveShown() {
        val store = recorded(UTC)
        val review = reviewForecast(store, withMeal, from, end, UTC)
        assertTrue(review.points.size > 20)
        assertEquals(store.readings(from, end).size, review.origins)
        for (p in review.points) {
            val then = personalForecast(store, withMeal, UTC, at = p.t)
            val head = then.forecast!!.horizons.first { it.minutes == 30 }
            assertEquals(p.t + 30 * MIN, p.x)
            assertEquals(then.readings.last().mgdl, p.mgdl, 0.0)
            assertEquals(listOf(head.point, head.low, head.high), listOf(p.point, p.low, p.high))
            val best = store.readings(p.x - 450_000, p.x + 450_000).sortedWith(compareBy({ Math.abs(it.ts - p.x) }, { it.ts })).firstOrNull()
            assertEquals(best?.mgdl, p.actual)
        }
    }

    @Test fun errorsShareInsideAndTheNoChangeGuess() {
        val t = real(wallUtc(2026, 1, 10, 12), UTC)
        val store = steps(t, 48).apply { upsert(t + 15 * MIN, 100.0); upsert(t + 30 * MIN, 130.0); addMeal(t, 45.0) }
        val one = reviewForecast(store, withMeal, t, t, UTC)
        assertEquals(listOf(1, 1), listOf(one.origins, one.count))
        assertEquals(listOf(0.0, 30.0, 1.0), listOf(one.mae, one.holdMae, one.inside))
        assertEquals(ReviewPoint(t, t + 30 * MIN, 100.0, 130.0, 120.0, 140.0, 130.0), one.points[0])
        store.upsert(t + 30 * MIN, 145.0)
        val two = reviewForecast(store, withMeal, t, t, UTC)
        assertEquals(listOf(15.0, 45.0, 0.0), listOf(two.mae, two.holdMae, two.inside))
    }

    @Test fun aReadingCountsOnlyWithin7AndAHalfMinutes() {
        fun later(seconds: Long) = reviewForecast(steps(T, 48).apply { upsert(T + seconds * 1000, 120.0) }, base, T, T, UTC)
        for (s in listOf(1350L, 1800L, 2250L)) assertEquals(1, later(s).count)
        for (s in listOf(1320L, 2280L)) {
            val r = later(s)
            assertEquals(0, r.count)
            assertNull(r.mae); assertNull(r.holdMae); assertNull(r.inside)
            assertNull(r.points[0].actual)
        }
    }

    @Test fun changingWhatComesAfterTLeavesTheForecastUnchanged() {
        val at = real(replay.readings[380].ts, UTC)
        fun forecasts(points: List<ReviewPoint>) = points.filter { it.t <= at }.map { listOf(it.t.toDouble(), it.mgdl, it.point, it.low, it.high) }
        val cut = reviewForecast(recorded(UTC), withMeal, from, end, UTC).points
        assertTrue(forecasts(cut).size > 5)
        val store = recorded(UTC)
        store.readings(at + 1, end + DAY_MS).forEach { store.upsert(it.ts, 400.0) }
        store.deleteMealsFrom(at + 1)
        store.addMeal(at + 1, 300.0)
        val changed = reviewForecast(store, withMeal, from, end, UTC).points
        assertEquals(forecasts(cut), forecasts(changed))
        assertEquals(400.0, changed.filter { it.t <= at }.last().actual!!, 0.0)
    }

    @Test fun aMealLoggedAfterwardsWithAnEarlierTimeIsCounted() {
        val store = steps(T, 48)
        val plain = reviewForecast(store, withMeal, T, T, UTC).points[0]
        store.addMeal(T - 20 * MIN, 45.0)
        assertNotEquals(plain.point, reviewForecast(store, withMeal, T, T, UTC).points[0].point, 0.0)
    }

    @Test fun noModelTooLittleHistoryAndDenseReadings() {
        val none = reviewForecast(steps(T, 48), null, T - DAY_MS, T, UTC)
        assertEquals(listOf(0, 0, 48), listOf(none.count, none.points.size, none.origins))
        assertEquals(NO_MODEL, none.reason)
        // Only the times with at least 24 of the past 48 quarter hours are forecast.
        val short = reviewForecast(steps(T, 30), base, T - DAY_MS, T, UTC)
        assertEquals(30, short.origins)
        assertNull(short.reason)
        assertEquals(7, short.points.size)
        val dense = MemoryStore().apply { repeat(900) { k -> upsert(T - k * MIN, 100.0 + k % 7) } }
        val review = reviewForecast(dense, base, T - 60 * MIN + 1, T, UTC)
        assertEquals(60, review.origins)
        assertTrue(review.points.size in 4..5)
    }
}

class CalibrationTest {
    private val at = real(replay.readings[400].ts, UTC)
    private fun horizons(store: MemoryStore, calibrate: Boolean = true, models: Models = base, zone: ZoneId = UTC) =
        personalForecast(store, models, zone, at = at, calibrate = calibrate).forecast!!.horizons

    @Test fun sumOverCountPlus48OfTheErrorsInTheSamePartOfTheDay() {
        for (zone in listOf(UTC, TAIPEI)) {
            val t = real(wallUtc(2026, 1, 10, 13), zone)
            fun made(origin: Long, value: Double, known: Long = origin + 30 * MIN) = Residual(origin, known, value)
            val same = listOf(made(t - DAY_MS, 10.0), made(t - DAY_MS + 4 * HOUR_MS, 20.0), made(t - 40 * MIN, 30.0))
            assertEquals(0.0, offsetFrom(emptyList(), t, zone), 0.0)
            assertEquals(60.0 / 51, offsetFrom(same, t, zone), 1e-10) // 12:20 and 17:00 count as afternoon
            val unused = listOf(
                made(t - 90 * MIN, 99.0), // 11:30, another part of the day
                made(t - 10 * MIN, 99.0), // not answered yet
                made(t - DAY_MS, 99.0, t - CALIB_WINDOW), // too old
            )
            assertEquals(60.0 / 51, offsetFrom(same + unused, t, zone), 1e-10)
        }
    }

    @Test fun movesPointsAndIntervalsTogetherAndNothingWithoutPastErrors() {
        val store = recorded(UTC)
        val plain = horizons(store, calibrate = false)
        horizons(store).forEachIndexed { i, h ->
            val by = h.point - plain[i].point
            assertTrue(Math.abs(by) > 0.01)
            assertEquals(by, h.low - plain[i].low, 1e-9)
            assertEquals(by, h.high - plain[i].high, 1e-9)
        }
        // Just enough history for one forecast: no earlier time had enough to be forecast.
        val first = MemoryStore().apply { repeat(24) { k -> upsert(at - k * 15 * MIN, 100.0 + k) } }
        assertEquals(horizons(first, calibrate = false), horizons(first))
    }

    @Test fun changedEarlierReadingsChangeTheCorrection() {
        val store = recorded(UTC)
        val before = horizons(store)
        store.readings(at - DAY_MS - 60 * MIN, at - DAY_MS + 60 * MIN).forEach { store.upsert(it.ts, it.mgdl + 60) }
        assertNotEquals(before, horizons(store))
        assertEquals(horizons(recorded(UTC), calibrate = false), horizons(store, calibrate = false))
    }

    @Test fun thePostMealModelIsNotCorrected() {
        val store = recorded(UTC).apply { addMeal(at - 30 * MIN, 45.0) }
        assertEquals(PredictionKind.MEAL, personalForecast(store, withMeal, UTC, at = at).forecast!!.kind)
        assertEquals(horizons(store, calibrate = false, models = withMeal), horizons(store, models = withMeal))
    }
}

/** A small stack: by default the meta-learner answers with constants. */
private fun stackFile(point: Double = 0.0, rise: Double = -5.0, fall: Double = -5.0, k: Double = 0.5, sha: String = MODEL_SHA): JSONObject {
    fun zeros(n: Int) = List(n) { 0.0 }
    fun ones(n: Int) = List(n) { 1.0 }
    fun constant(width: Int, intercept: Double) = mapOf("intercept" to intercept, "coef" to zeros(width))
    fun forest() = mapOf("baseline" to 0.0, "trees" to listOf(mapOf("feature" to listOf(-1), "threshold" to listOf(0), "left" to listOf(-1), "right" to listOf(-1), "value" to listOf(0))))
    return JSONObject(
        mapOf(
            "version" to 1, "kind" to "stack15", "horizon" to 30,
            "network" to mapOf("file" to "model.json", "sha256" to sha),
            "features" to mapOf("count" to 154, "rounding" to "fround"),
            "boosting" to mapOf("point" to forest(), "rise" to forest(), "fall" to forest()),
            "ridge" to mapOf("mean" to zeros(154), "scale" to ones(154), "point" to constant(154, 0.0), "rise" to constant(154, 0.0), "fall" to constant(154, 0.0)),
            "meta" to mapOf(
                "inputs" to listOf(
                    "network_point", "network_rise", "network_fall", "boosting_point", "boosting_rise", "boosting_fall",
                    "ridge_point", "ridge_rise", "ridge_fall", "now_mgdl",
                ),
                "mean" to zeros(10), "scale" to ones(10),
                "point" to constant(10, point), "rise" to constant(10, rise), "fall" to constant(10, fall),
            ),
            "interval" to mapOf("kind" to "width_g1.0", "k" to k, "min_width" to 1),
            "thresholds" to mapOf("rise" to -1, "fall" to -0.5),
        ),
    )
}

class StackTest {
    private val network = NetworkOutput(point = 3.0, q10 = -10.0, q90 = 20.0, rise = 0.0, fall = 0.0)
    // (159 - 130) / 50 = 0.58 lies above its Float32 value, which is where the split is.
    private val features = Features(159.0, List(48) { doubleArrayOf(0.0, 1.0, 0.0) }, doubleArrayOf(0.58, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))

    @Test fun treesReadFloat32InputsAndTheIntervalSurroundsThePoint() {
        val file = stackFile(k = 0.5)
        file.getJSONObject("boosting").put(
            "point",
            JSONObject(mapOf("baseline" to 1, "trees" to listOf(mapOf("feature" to listOf(144, -1, -1), "threshold" to listOf(0.58f.toDouble(), 0, 0), "left" to listOf(1, -1, -1), "right" to listOf(2, -1, -1), "value" to listOf(0, 2, 4))))),
        )
        file.getJSONObject("meta").getJSONObject("point").getJSONArray("coef").put(3, 1) // boosting_point
        val got = combine(loadStack(file, MODEL_SHA), network, features)
        assertEquals(3.0, got.boosting.point, 0.0) // left branch
        assertEquals(listOf(3.0, -12.0, 18.0), listOf(got.change, got.low, got.high))
        assertEquals(Trend.FLAT, got.trend)
    }

    @Test fun minimumWidthAndTrendFromTheThresholds() {
        val narrow = NetworkOutput(3.0, 5.0, 5.0, 0.0, 0.0)
        fun trend(rise: Double, fall: Double) = combine(loadStack(stackFile(rise = rise, fall = fall), MODEL_SHA), narrow, features)
        assertEquals(1.0, trend(-5.0, -5.0).high - trend(-5.0, -5.0).low, 0.0)
        assertEquals(Trend.RISING, trend(0.0, -5.0).trend)
        assertEquals(Trend.FALLING, trend(-5.0, 0.0).trend)
        assertEquals(Trend.RISING, trend(0.0, 0.0).trend) // 1 over the rise threshold, 0.5 over the fall one
        assertEquals(Trend.FALLING, trend(-0.9, 0.5).trend)
    }

    @Test fun rejectsAnotherNetworkAndDamagedFiles() {
        fun message(block: () -> Unit) = runCatching(block).exceptionOrNull()?.message.orEmpty()
        assertTrue(message { loadStack(stackFile(), "0".repeat(64)) }.contains("sha256"))
        loadStack(stackFile(sha = "0".repeat(64)), null) // shape only, as on import
        val reordered = stackFile().apply { getJSONObject("meta").put("inputs", org.json.JSONArray(listOf("now_mgdl") + List(9) { "x" })) }
        assertTrue(message { loadStack(reordered, MODEL_SHA) }.contains("meta.inputs"))
        val looping = stackFile().apply {
            getJSONObject("boosting").put("rise", JSONObject(mapOf("baseline" to 0, "trees" to listOf(mapOf("feature" to listOf(0), "threshold" to listOf(0), "left" to listOf(0), "right" to listOf(0), "value" to listOf(0))))))
        }
        assertTrue(message { loadStack(looping, MODEL_SHA) }.contains("child"))
        val short = stackFile().apply { getJSONObject("ridge").getJSONObject("point").getJSONArray("coef").remove(0) }
        assertTrue(message { loadStack(short, MODEL_SHA) }.contains("ridge.point"))
    }

    /** Flat 100 mg/dL every 15 minutes for four days, ending at [end]. */
    private fun flat(end: Long) = MemoryStore().apply { repeat(4 * 96) { k -> upsert(end - k * 15 * MIN, 100.0) } }
    private val end = wallUtc(2026, 1, 10, 8)
    private val store = flat(end)
    private val stacked = Models(model, null, loadStack(stackFile(point = 20.0, rise = 9.0), MODEL_SHA))
    private fun horizons(models: Models, calibrate: Boolean) = personalForecast(store, models, UTC, at = end, calibrate = calibrate).forecast!!

    @Test fun thirtyMinutesAndTheTrendComeFromTheStack() {
        val a = horizons(base, false)
        val b = horizons(stacked, false)
        assertEquals(listOf(a.horizons[0], a.horizons[2]), listOf(b.horizons[0], b.horizons[2]))
        assertEquals(30, b.horizons[1].minutes)
        assertEquals(120.0, b.horizons[1].point, 1e-9)
        assertEquals(Trend.RISING, b.trend)
    }

    @Test fun theCorrectionUsesTheErrorsOfThePredictorInUse() {
        val before = horizons(base, true) // fills the cache for the network first
        val after = horizons(stacked, true)
        assertEquals(listOf(before.horizons[0], before.horizons[2]), listOf(after.horizons[0], after.horizons[2]))
        // Every past stack error is -20, so the offset is -20 n / (n + 48).
        val offset = after.horizons[1].point - 120
        val n = -48 * offset / (20 + offset)
        assertTrue(n > 1)
        assertEquals(Math.round(n).toDouble(), n, 1e-6)
    }

    @Test fun reviewAndATriedOutMeal() {
        val review = reviewForecast(store, stacked, end - 120 * MIN, end, UTC, calibrate = false)
        assertTrue(review.points.all { Math.abs(it.point - 120) < 1e-9 })
        assertEquals(20.0, review.mae!!, 1e-9)
        val tried = personalForecast(store, stacked, UTC, at = end, typed = ForecastMeal(end, 60.0), calibrate = false)
        assertEquals(120.0, tried.forecast!!.horizons[1].point, 1e-9)
        assertEquals(120.0, tried.without!!.horizons[1].point, 1e-9)
    }

    @Test fun thePostMealModelStillTakesOver() {
        val eaten = ForecastMeal(end, 60.0)
        val after = personalForecast(store, Models(model, mealModel, stacked.stack), UTC, at = end, typed = eaten)
        assertEquals(personalForecast(store, withMeal, UTC, at = end, typed = eaten).forecast, after.forecast)
        assertEquals(PredictionKind.MEAL, after.forecast!!.kind)
    }
}

class FoodTableTest {
    private fun names(text: String) = estimateCarbs(text).items.map { it.name }

    @Test fun everyFoodInOnePartIsCounted() {
        val r = estimateCarbs("雞胸沙拉")
        assertEquals(listOf("沙拉" to 8), r.items.map { it.name to it.carbs })
        assertEquals(emptyList<String>(), r.unknown)
        assertEquals(listOf("雞胸", "沙拉"), names("雞胸和沙拉"))
    }

    @Test fun aFoodWrittenOntoADishNameIsItsFilling() {
        assertEquals(listOf("蛋餅"), names("玉米蛋餅"))
        assertEquals(listOf("玉米", "蛋餅"), names("玉米加蛋餅"))
        assertEquals(listOf("牛肉麵"), names("牛肉麵"))
        assertEquals(70, estimateCarbs("兩個鮪魚玉米蛋餅").total)
    }

    @Test fun leftoverFoodTextIsUnknownButModifiersAreNot() {
        val r = estimateCarbs("酪梨佛跳牆沙拉")
        assertEquals(listOf("酪梨", "沙拉"), r.items.map { it.name })
        assertEquals(listOf("佛跳牆"), r.unknown)
        for (text in listOf("一個便當", "大碗牛肉麵", "珍奶半糖去冰", "烤雞胸沙拉", "午餐吃了一碗白飯", "熱的拿鐵", "紅茶、少冰", "雞胸和沙拉加一個飯糰")) {
            assertEquals(text, emptyList<String>(), estimateCarbs(text).unknown)
        }
    }

    @Test fun everyKeywordResolvesToItselfOnce() {
        assertEquals(FOOD_WORDS.size, FOOD_WORDS.toSet().size)
        for (word in FOOD_WORDS) {
            val r = estimateCarbs(word)
            assertEquals(word, listOf(word to 1.0), r.items.map { it.name to it.count })
            assertEquals(word, emptyList<String>(), r.unknown)
        }
    }

    @Test fun addedFoods() {
        val cases = mapOf(
            "雞腿飯" to 90, "廣東粥" to 36, "燒餅" to 41, "油條" to 19, "肉圓" to 49, "湯圓5顆" to 45, "花生湯圓" to 9, "三角飯糰" to 40,
            "可頌" to 28, "鳳梨酥" to 28, "兩個蛋塔" to 50, "布丁" to 17, "仙草" to 11, "洋芋片" to 33, "葡萄" to 17, "火龍果" to 16,
            "地瓜葉" to 4, "鹹豆漿" to 5, "運動飲料" to 42, "啤酒2罐" to 58, "豬血糕一支" to 38, "三合一咖啡" to 15, "紅豆湯" to 50,
        )
        for ((text, carbs) in cases) assertEquals(text, carbs, estimateCarbs(text).total)
    }

    @Test fun sources() {
        val r = estimateCarbs("燒餅、白飯、醣 10、佛跳牆")
        assertEquals(listOf("FDA R2700401 51.1g/100g × 80g", "估計", "直接輸入"), r.items.map { it.basis })
        assertEquals(listOf("佛跳牆"), r.unknown)
    }

    @Test fun aRiceBallNamedAfterARiceDishIsStillARiceBall() {
        for (name in listOf("雞肉飯糰", "牛肉飯糰", "排骨飯糰")) {
            val r = estimateCarbs(name)
            assertEquals(name, 45, r.total)
            assertEquals(name, emptyList<String>(), r.unknown)
        }
        assertEquals(60, estimateCarbs("雞肉飯").total)
    }
}

class ForecastViewTest {
    private val t = wallUtc(2026, 1, 1, 12)
    private val answer = PersonalForecast(
        t = t, next = null,
        readings = listOf(ForecastReading(t - 15 * MIN, 110.0), ForecastReading(t, 120.0)),
        meals = emptyList(), typed = null,
        forecast = Prediction(PredictionKind.BASE, Trend.RISING, listOf(15, 30, 60).map { HorizonValue(it, 120.0 + it, 100.0, 200.0) }),
        without = null, actual = emptyList(), reason = null, coverage = 1.0,
    )

    @Test fun headlineIsThe30MinuteValueAndTheLineStartsAtTheLatestReading() {
        val view = forecastView(answer)!!
        assertEquals(30, view.head!!.minutes)
        assertEquals(150.0, view.head!!.point, 0.0)
        assertEquals(120.0, view.mgdl, 0.0)
        assertEquals(ViewPoint(t, 120.0), view.line.first())
        assertEquals(ViewPoint(t + 60 * MIN, 180.0, 100.0, 200.0), view.line.last())
        assertEquals(t - 180 * MIN to t + 65 * MIN, view.window)
    }

    @Test fun noForecastShowsTheReasonAndNoModelShowsNothing() {
        val reason = "最新讀值已超過 30 分鐘，不顯示預測"
        assertEquals(ForecastView(reason, t), forecastView(answer.copy(forecast = null, reason = reason)))
        assertNull(forecastView(null))
        assertNull(forecastView(answer.copy(forecast = null, reason = NO_MODEL)))
        assertEquals(listOf(1L, 2L, 3L), mergeReadings(listOf(ForecastReading(2, 2.0), ForecastReading(3, 3.0)), listOf(ForecastReading(1, 1.0), ForecastReading(2, 2.0))).map { it.ts })
    }

    @Test fun aTriedOutMealRisesToItsPeak() {
        val skip = Prediction(PredictionKind.BASE, Trend.FLAT, listOf(15, 30, 60).map { HorizonValue(it, 121.4, 100.0, 200.0) })
        val v = tryView(answer.copy(typed = ForecastMeal(t, 50.0), without = skip))!!
        assertEquals(listOf(120, 180, 60, 60, 59), listOf(v.mgdl, v.peak, v.rise, v.minutes, v.extra))
        assertEquals(60, v.reach)
        assertEquals("目前無法試算", tryView(answer)!!.reason)
        assertNull(tryView(answer.copy(reason = NO_MODEL)))
    }

    @Test fun lookBackErrorsToOneDecimal() {
        val point = ReviewPoint(t, t + 30 * MIN, 100.0, 110.0, 90.0, 130.0, 112.0)
        val review = Review(null, 30, 3, 1, 9.96, 12.04, 0.806, listOf(point))
        val v = reviewView(review)!!
        assertEquals(listOf(10.0, 12.0, 2.0), listOf(v.mae, v.hold, v.better))
        assertEquals(listOf(81, 1), listOf(v.inside, v.count))
        assertEquals(listOf(ViewPoint(point.x, 110.0, 90.0, 130.0)), v.line)
        assertEquals(-2.0, reviewView(review.copy(mae = 14.0))!!.better, 0.0)
        assertTrue(reviewView(review.copy(count = 0))!!.reason!!.contains("30 分鐘後"))
        assertTrue(reviewView(review.copy(count = 0, points = emptyList()))!!.reason!!.contains("12 小時"))
        assertEquals(ReviewView("最新讀值已超過 30 分鐘"), reviewView(review.copy(count = 0, reason = "最新讀值已超過 30 分鐘")))
        assertNull(reviewView(review.copy(origins = 0)))
        assertNull(reviewView(review.copy(reason = NO_MODEL)))
        assertNull(reviewView(null))
    }
}

/** The real exported stack against GlucoGuard's golden output; skipped without model-demo (not in the repo). */
class StackGoldenTest {
    @Test fun modelDemoStackGolden() {
        // Gradle runs unit tests in android/app.
        val dir = listOf("../../model-demo", "model-demo").map { File(it) }.firstOrNull { it.isDirectory }
        val files = listOf("model.json", "replay.json", "stack.json", "stack_golden.json")
        org.junit.Assume.assumeTrue(dir != null && files.all { File(dir, it).exists() })
        fun read(name: String) = File(dir, name)
        val bytes = read("model.json").readBytes()
        val real = loadModel(JSONObject(String(bytes)))
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val stack = loadStack(JSONObject(read("stack.json").readText()), sha)
        val rec = loadRecording(JSONObject(read("replay.json").readText()))
        val golden = JSONObject(read("stack_golden.json").readText())
        val cases = golden.getJSONArray("cases")
        assertEquals(50, cases.length())
        val first = golden.getJSONArray("x_of_first_case")
        val x = stackInputs(evaluate(real, rec.readings, rec.meals, cases.getJSONObject(0).getLong("t"))!!.features)
        assertEquals((0 until first.length()).map { first.getDouble(it) }, x.toList())
        var worst = 0.0
        fun close(actual: List<Double>, expected: org.json.JSONArray) {
            assertEquals(expected.length(), actual.size)
            actual.forEachIndexed { i, v -> worst = maxOf(worst, Math.abs(v - expected.getDouble(i))) }
        }
        for (k in 0 until cases.length()) {
            val c = cases.getJSONObject(k)
            val e = evaluate(real, rec.readings, rec.meals, c.getLong("t"))!!
            val got = combine(stack, e.network, e.features)
            val now = e.features.now
            close(listOf(now), org.json.JSONArray(listOf(c.getDouble("now"))))
            close(listOf(e.network.point, e.network.rise, e.network.fall, e.network.q10, e.network.q90), c.getJSONArray("network"))
            close(listOf(got.boosting.point, got.boosting.rise, got.boosting.fall), c.getJSONArray("boosting"))
            close(listOf(got.ridge.point, got.ridge.rise, got.ridge.fall), c.getJSONArray("ridge"))
            close(listOf(got.rise, got.fall), org.json.JSONArray(listOf(c.getDouble("rise"), c.getDouble("fall"))))
            close(listOf(now + got.change, now + got.low, now + got.high), org.json.JSONArray(listOf(c.getDouble("point"), c.getDouble("low"), c.getDouble("high"))))
            assertEquals(c.getString("trend"), got.trend.name.lowercase())
        }
        assertTrue("largest difference $worst", worst < 0.01)
    }
}
