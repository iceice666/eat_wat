package app.eatwat

import app.eatwat.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

// Fixtures are copies of the web version's test/fixtures (random weights,
// synthetic data); golden.json holds PyTorch's output for them.
private fun fixture(name: String): JSONObject =
    JSONObject(ForecastTest::class.java.getResource("/forecast/$name")!!.readText())

private object Fixtures {
    val rawModel = fixture("model.json")
    val model = loadModel(rawModel)
    val recording = loadRecording(fixture("replay.json"))
    val readings = recording.readings
    val meals = recording.meals
    val cases: List<JSONObject> = fixture("golden.json").getJSONArray("cases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
}

private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toInstant(ZoneOffset.UTC).toEpochMilli()

class ForecastTest {
    private val tolerance = 0.01 // mg/dL

    @Test fun matchesPyTorchGolden() {
        val cases = Fixtures.cases
        assertTrue(cases.isNotEmpty())
        for (expected in cases) {
            val t = expected.getLong("t")
            val actual = forecast(Fixtures.model, Fixtures.readings, Fixtures.meals, t)!!
            for ((key, got) in listOf("point" to actual.point, "low" to actual.low, "high" to actual.high)) {
                val want = expected.getJSONArray(key)
                for (h in 0 until 3) assertEquals("$key[$h] at $t", want.getDouble(h), got[h], tolerance)
            }
            assertEquals("trend at $t", expected.getString("trend"), actual.trend.name.lowercase())
        }
    }

    @Test fun fixturesCoverTrendsGapsAndMeals() {
        assertEquals(setOf("rising", "flat", "falling"), Fixtures.cases.map { it.getString("trend") }.toSet())
        val steps = Fixtures.cases.flatMap { buildFeatures(Fixtures.readings, Fixtures.meals, it.getLong("t"))!!.sequence }
        assertTrue(steps.any { it[1] == 0.0 })
        assertTrue(steps.any { it[2] > 0 })
    }

    @Test fun nothingAfterOriginIsUsed() {
        for (c in Fixtures.cases) {
            val t = c.getLong("t")
            val readings = Fixtures.readings.filter { it.ts <= t }
            val meals = Fixtures.meals.filter { it.ts <= t }
            val past = forecast(Fixtures.model, readings, meals, t)
            val noisy = forecast(
                Fixtures.model,
                readings + ForecastReading(t + 1, 400.0) + ForecastReading(t + 5 * MIN_MS, 40.0),
                meals + ForecastMeal(t + 1, 500.0),
                t,
            )
            assertEquals(past, noisy)
            assertEquals(past, forecast(Fixtures.model, Fixtures.readings, Fixtures.meals, t))
        }
    }

    @Test fun loadModelRejectsOtherKindsAndShapes() {
        val linear = JSONObject(Fixtures.rawModel.toString()).put("kind", "linear")
        assertTrue(runCatching { loadModel(linear) }.exceptionOrNull()!!.message!!.contains("kind"))
        val wrong = JSONObject(Fixtures.rawModel.toString())
        wrong.getJSONObject("weights").put("point.bias", JSONObject().put("shape", JSONArray(listOf(2))).put("data", JSONArray(listOf(0, 0))))
        assertTrue(runCatching { loadModel(wrong) }.exceptionOrNull()!!.message!!.contains("point.bias"))
    }
}

class FeaturesTest {
    private val t = utc(2026, 1, 1, 6, 0)

    @Test fun missingReadingsAndTolerance() {
        val readings = listOf(
            ForecastReading(t - 60 * MIN_MS - 450_000, 90.0), // exactly on the limit of t-60
            ForecastReading(t - 30 * MIN_MS - 451_000, 200.0), // 449 s from t-45, 451 s from t-30
            ForecastReading(t, 130.0),
        )
        val f = buildFeatures(readings, emptyList(), t)!!
        assertEquals(130.0, f.now, 0.0)
        assertEquals(48, f.sequence.size)
        assertArrayEquals(doubleArrayOf(-1.0, 1.0, 0.0), f.sequence[43], 0.0)
        assertArrayEquals(doubleArrayOf(70.0 / 40, 1.0, 0.0), f.sequence[44], 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0), f.sequence[45], 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 0.0), f.sequence[47], 0.0)
        assertArrayEquals(doubleArrayOf(-1.0, 70.0 / 40, 0.0, 0.0, 0.0), f.side.copyOfRange(5, 10), 0.0)
        assertEquals(0.0, f.side[0], 0.0)
        assertEquals(1.0, f.side[1], 1e-12) // 06:00 is a quarter of the day
    }

    @Test fun mealBinsAndUnknownCarbs() {
        val meals = listOf(
            ForecastMeal(t - 15 * MIN_MS, 20.0), // belongs to the t-15 step
            ForecastMeal(t - 15 * MIN_MS + 1, 10.0),
            ForecastMeal(t, 30.0),
            ForecastMeal(t, null),
        )
        val f = buildFeatures(listOf(ForecastReading(t, 100.0)), meals, t)!!
        assertEquals(1.0, f.sequence[46][2], 0.0)
        assertEquals(2.0, f.sequence[47][2], 0.0)
    }

    @Test fun nullWithoutReadingNearOrigin() {
        assertNull(buildFeatures(emptyList(), emptyList(), t))
        assertNull(buildFeatures(listOf(ForecastReading(t - 451_000, 100.0)), emptyList(), t))
        assertNull(buildFeatures(listOf(ForecastReading(t + 1000, 100.0)), emptyList(), t))
    }

    @Test fun wallClockShiftsByZoneOffset() {
        val taipei = ZoneId.of("Asia/Taipei")
        assertEquals(t + 8 * HOUR_MS, wallClock(t, taipei))
        // New York: winter is -5, summer is -4.
        val ny = ZoneId.of("America/New_York")
        assertEquals(t - 5 * HOUR_MS, wallClock(t, ny))
        val july = utc(2026, 7, 1, 12, 0)
        assertEquals(july - 4 * HOUR_MS, wallClock(july, ny))
    }
}

class MealModelTest {
    // One horizon per tree depth; feature 10 is minutes since the meal.
    private fun model(gain: Double = 1.0) = loadMealModel(
        JSONObject(
            """{"version":1,"kind":"trees","features":20,"gain":$gain,"horizons":[
              {"minutes":30,"base":5,"low":-10,"high":12,"trees":[{"f":[10,-1,-1],"t":[30,20,-20],"l":[1,0,0],"r":[2,0,0]}]},
              {"minutes":15,"base":1,"low":-4,"high":4,"trees":[{"f":[-1],"t":[2],"l":[0],"r":[0]}]}
            ]}""",
        ),
    )

    @Test fun treesGoLeftOnLessOrEqual() {
        val x = DoubleArray(20)
        x[10] = 30.0
        assertEquals(listOf(25.0, 3.0), evaluateTrees(model(), x))
        x[10] = 30.0001
        assertEquals(listOf(-15.0, 3.0), evaluateTrees(model(), x))
        assertEquals(listOf(-30.0, 6.0), evaluateTrees(model(gain = 2.0), x))
    }

    @Test fun rejectsBadFiles() {
        val wrongWidth = """{"version":1,"kind":"trees","features":19,"gain":1,"horizons":[{"minutes":30,"base":0,"low":0,"high":0,"trees":[]}]}"""
        assertNotNull(runCatching { loadMealModel(JSONObject(wrongWidth)) }.exceptionOrNull())
        val outside = """{"version":1,"kind":"trees","features":20,"gain":1,"horizons":[{"minutes":30,"base":0,"low":0,"high":0,"trees":[{"f":[0],"t":[1],"l":[5],"r":[0]}]}]}"""
        assertNotNull(runCatching { loadMealModel(JSONObject(outside)) }.exceptionOrNull())
        assertNotNull(runCatching { loadMealModel(JSONObject().put("version", 1).put("kind", "lstm")) }.exceptionOrNull())
    }

    @Test fun usedOnlyWithinTwoHoursOfAMeal() {
        val meal = Fixtures.meals.first { m -> Fixtures.readings.count { it.ts in m.ts - 12 * HOUR_MS..m.ts } > 40 }
        val t = Fixtures.readings.last { it.ts <= meal.ts + 60 * MIN_MS }.ts
        val input = mealFeatures(Fixtures.model, Fixtures.readings, Fixtures.meals, t)!!
        assertEquals(MEAL_FEATURES, input.x.size)
        assertEquals((t - Fixtures.meals.filter { it.ts <= t }.maxOf { it.ts }).toDouble() / MIN_MS, input.x[10], 0.0)
        val p = mealForecast(model(), Fixtures.model, Fixtures.readings, Fixtures.meals, t)!!
        assertEquals(PredictionKind.MEAL, p.kind)
        assertEquals(listOf(15, 30), p.horizons.map { it.minutes })

        // Without any meal before t, the base model answers.
        val noMeals = emptyList<ForecastMeal>()
        assertNull(mealFeatures(Fixtures.model, Fixtures.readings, noMeals, t))
        assertEquals(PredictionKind.BASE, predict(Fixtures.model, model(), true, Fixtures.readings, noMeals, t)!!.kind)
        assertEquals(PredictionKind.BASE, predict(Fixtures.model, model(), false, Fixtures.readings, Fixtures.meals, t)!!.kind)
    }
}

class ReplayTest {
    private val rec = Fixtures.recording

    @Test fun stateAroundOrigin() {
        val t = rec.readings[400].ts
        val s = replayState(rec, Fixtures.model, null, t + 1000, null, true)
        assertEquals(t, s.t)
        assertEquals(rec.readings[401].ts, s.next)
        assertEquals(t, s.readings.last().ts)
        assertTrue(s.readings.all { it.ts in t - 180 * MIN_MS..t })
        assertTrue(s.meals.all { it.ts in t - 180 * MIN_MS..t })
        assertTrue(s.actual.isNotEmpty() && s.actual.all { it.ts > t && it.ts <= t + 120 * MIN_MS })
        assertEquals(forecast(Fixtures.model, rec.readings, rec.meals, t)!!.toPrediction(), s.forecast)
        assertEquals(listOf(15, 30, 60), s.forecast!!.horizons.map { it.minutes })
    }

    @Test fun typedMealChangesForecastAndKeepsTheOther() {
        val t = rec.readings[400].ts
        val plain = replayState(rec, Fixtures.model, null, t, null, true)
        assertNull(plain.without)
        val eaten = replayState(rec, Fixtures.model, null, t, TypedMeal(t, 80.0), true)
        assertEquals(TypedMeal(t, 80.0), eaten.typed)
        assertEquals(plain.forecast, eaten.without)
        assertNotEquals(plain.forecast!!.horizons[1].point, eaten.forecast!!.horizons[1].point)
        assertNull(replayState(rec, Fixtures.model, null, t, TypedMeal(t + MIN_MS, 80.0), true).typed) // after the origin
    }

    @Test fun startAndLinearModel() {
        assertTrue(replayStart(rec) >= rec.readings.first().ts + DAY_MS)
        val s = replayState(rec, null, null, rec.readings[400].ts, null, true)
        assertNull(s.forecast)
        assertTrue(s.readings.isNotEmpty())
        assertTrue(isRecording(fixture("replay.json")))
        assertFalse(isRecording(Fixtures.rawModel))
    }
}

class FoodTest {
    @Test fun countsUnitsAndSugarLevels() {
        assertEquals(listOf(60, 56), estimateCarbs("一碗白飯加珍奶半糖").items.map { it.carbs })
        assertEquals(60, estimateCarbs("水餃10顆").total)
        assertEquals(72, estimateCarbs("十二顆水餃").total)
        assertEquals(45, estimateCarbs("半個便當").total)
        assertEquals(32, estimateCarbs("兩片吐司、無糖豆漿").total)
        assertEquals(91, estimateCarbs("大碗牛肉麵").total)
    }

    @Test fun longestKeywordDirectGramsUnknown() {
        assertEquals("滷肉飯", estimateCarbs("滷肉飯").items[0].name)
        assertEquals(45, estimateCarbs("醣 45").total)
        assertEquals(60, estimateCarbs("60g").total)
        val r = estimateCarbs("香蕉和佛跳牆")
        assertEquals(25, r.total)
        assertEquals(listOf("佛跳牆"), r.unknown)
        assertTrue(estimateCarbs("").items.isEmpty())
    }
}
