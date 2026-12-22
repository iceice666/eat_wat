package app.eatwat

import app.eatwat.core.Flag
import app.eatwat.core.MealResponse
import app.eatwat.core.Reading
import app.eatwat.core.parseCsvRows
import app.eatwat.core.parseLibreViewCsv
import app.eatwat.data.Meal
import app.eatwat.data.mealsCsv
import app.eatwat.data.readingsCsv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ExportTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private fun at(d: Int, h: Int, mi: Int) = LocalDateTime.of(2026, 12, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test fun readingsCanBeImportedAgain() {
        // Day 3 to 22: the date order must not be guessed.
        val readings = listOf(
            Reading(at(3, 0, 5), 100.0, "graph", 3), Reading(at(3, 12, 20), 99.1, "csv"), Reading(at(22, 23, 59), 250.0, "latest"),
        )
        val text = readingsCsv(readings, zone)
        assertEquals("\uFEFF時間,記錄類型,歷史血糖 mg/dL,來源\r\n2026-12-03 00:05,0,100,graph\r\n", text.lines().take(2).joinToString("\r\n", postfix = "\r\n"))
        val back = parseLibreViewCsv(text, zone)
        assertEquals(readings.map { it.ts to it.mgdl }, back.readings.map { it.ts to it.mgdl })
        assertEquals("mg/dL", back.unit)
        assertEquals(0, back.rowsSkipped)
    }

    @Test fun lowReadingsStayMgdl() {
        val back = parseLibreViewCsv(readingsCsv(listOf(Reading(at(3, 8, 0), 30.0, "graph")), zone), zone)
        assertEquals(listOf(30.0), back.readings.map { it.mgdl })
    }

    @Test fun mealsKeepTextAndFigures() {
        val full = Meal(1, at(22, 12, 30), "牛肉麵, \"大\"", "午餐", 85.5, "第一行\n第二行")
        val response = MealResponse(
            baseline = 95.0, peak = 171.0, minutesToPeak = 45, delta = 76.0, delta2h = -3.2, iauc = 60.5,
            flags = listOf(Flag.GAP, Flag.OVERLAP),
        )
        val rows = parseCsvRows(mealsCsv(listOf(full to response, Meal(2, at(22, 19, 0), "水") to MealResponse()), zone))
        assertEquals(3, rows.size)
        assertEquals(
            listOf(
                "2026-12-22 12:30", "午餐", "牛肉麵, \"大\"", "85.5", "第一行\n第二行", "95", "171", "76", "45", "-3.2", "60.5",
                "${Flag.GAP.text}；${Flag.OVERLAP.text}",
            ),
            rows[1],
        )
        assertEquals(listOf("2026-12-22 19:00", "", "水") + List(9) { "" }, rows[2])
        assertTrue(rows.all { it.size == rows[0].size })
    }

    @Test fun mealsAreNotTakenForReadings() {
        val meals = listOf(0.0, 1.0).map { Meal(0, at(22, 12, 0), "茶", carbs = it, note = "120") to MealResponse(baseline = 95.0) }
        assertTrue(parseLibreViewCsv(mealsCsv(meals, zone), zone).readings.isEmpty())
    }
}
