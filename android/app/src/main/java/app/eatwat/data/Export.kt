package app.eatwat.data

import app.eatwat.core.MealResponse
import app.eatwat.core.Reading
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val EXPORT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

private fun time(ts: Long, zone: ZoneId) = EXPORT_TIME.format(Instant.ofEpochMilli(ts).atZone(zone))

/** At most one decimal, always with a point, and empty for a missing value. */
private fun num(v: Double?): String =
    v?.let { BigDecimal.valueOf(it).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() }.orEmpty()

private fun field(s: String) = if (s.any { it in ",\"\r\n" }) "\"${s.replace("\"", "\"\"")}\"" else s

/** The byte order mark makes Excel read the file as UTF-8. */
private fun csv(rows: List<List<String>>) = rows.joinToString("", prefix = "\uFEFF") { r -> r.joinToString(",", postfix = "\r\n", transform = ::field) }

/**
 * All readings, in columns that parseLibreViewCsv and the web version's import read
 * back: record type 0 is a historic reading. Times are local, as LibreView writes them.
 */
fun readingsCsv(readings: List<Reading>, zone: ZoneId): String = csv(
    listOf(listOf("時間", "記錄類型", "歷史血糖 mg/dL", "來源")) +
        readings.map { listOf(time(it.ts, zone), "0", num(it.mgdl), it.source) },
)

/**
 * All meals with the figures of the analysis page. No header may contain 血糖:
 * that would let the glucose import take this file for its own.
 */
fun mealsCsv(meals: List<Pair<Meal, MealResponse>>, zone: ZoneId): String = csv(
    listOf(
        listOf(
            "時間", "餐別", "吃了什麼", "醣類 g", "備註", "餐前 mg/dL", "高峰 mg/dL", "上升 mg/dL",
            "到高峰 分鐘", "2 小時變化 mg/dL", "iAUC mg/dL·小時", "注意",
        ),
    ) + meals.map { (m, r) ->
        listOf(
            time(m.ts, zone), m.kind, m.title, num(m.carbs), m.note, num(r.baseline), num(r.peak), num(r.delta),
            r.minutesToPeak?.toString().orEmpty(), num(r.delta2h), num(r.iauc), r.flags.joinToString("；") { it.text },
        )
    },
)
