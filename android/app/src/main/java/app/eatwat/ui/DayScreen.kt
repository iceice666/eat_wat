package app.eatwat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.eatwat.core.DAY_MS
import app.eatwat.core.ForecastReading
import app.eatwat.core.ForecastView
import app.eatwat.core.HOUR_MS
import app.eatwat.core.MIN_MS
import app.eatwat.core.ReviewView
import app.eatwat.core.forecastView
import app.eatwat.core.mergeReadings
import app.eatwat.core.reviewView
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayScreen(s: UiState, vm: AppViewModel, padding: PaddingValues, onOpenMeal: (Long) -> Unit) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now()
    var picking by remember { mutableStateOf(false) }
    val from = s.day.atStartOfDay(zone).toInstant().toEpochMilli()
    val to = s.day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val inDay = s.dayReadings.filter { it.ts in from until to }.map { it.mgdl }
    val meals = s.dayMeals.sortedBy { it.meal.ts }
    val viz = LocalViz.current
    // Past days show no live forecast.
    val view = if (s.day == today) forecastView(s.own) else null
    val ahead = view?.takeIf { it.reason == null }
    val near = ahead != null && s.nearRange
    val review = s.review?.takeIf { it.day == s.day }?.let { reviewView(it.review) }

    // A forecast also goes stale with time alone.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(s.day == today) {
        if (s.day != today) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(60_000)
                vm.refreshForecast()
            }
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 88.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { vm.setDay(s.day.minusDays(1)) }) { Text("‹", fontSize = 20.sp) }
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(if (s.day == today) "今天 · ${fmtDate(s.day)}" else fmtDate(s.day, s.day.year != today.year), fontWeight = FontWeight.SemiBold)
                }
                FilledTonalIconButton(onClick = { vm.setDay(s.day.plusDays(1)) }, enabled = s.day < today) { Text("›", fontSize = 20.sp) }
            }
        }
        if (view != null) item { ForecastCard(view) }
        if (inDay.isNotEmpty()) item {
            TileGrid(
                listOf(
                    Triple("平均", fmtN(inDay.average()), "mg/dL"),
                    Triple("目標範圍內", fmtN(inDay.count { it in 70.0..180.0 } * 100.0 / inDay.size), "%"),
                    Triple("最高", fmtN(inDay.max()), "mg/dL"),
                    Triple("最低", fmtN(inDay.min()), "mg/dL"),
                ),
                columns = 2,
            )
        }
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("血糖與飲食", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    Text("mg/dL · 目標 70–180", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (ahead != null) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        listOf(true to "近況", false to "全天").forEachIndexed { i, (value, label) ->
                            SegmentedButton(
                                selected = s.nearRange == value, onClick = { vm.setNearRange(value) },
                                shape = SegmentedButtonDefaults.itemShape(i, 2),
                            ) { Text(label, fontSize = 13.sp) }
                        }
                    }
                    Legend(
                        listOf(LegendItem("讀值", viz.series[0]), LegendItem("預測", viz.series[1], dashed = true), LegendItem("80% 區間", viz.series[1], shade = true)),
                        Modifier.padding(top = 6.dp),
                    )
                }
                val dayPoints = s.dayReadings.map { ForecastReading(it.ts, it.mgdl) }
                val shown = ahead?.let { mergeReadings(dayPoints, it.past) } ?: dayPoints
                val xr = if (near) ahead!!.window else from to maxOf(from + DAY_MS, ahead?.window?.second ?: 0L)
                val ys = shown.filter { !near || it.ts >= xr.first }.map { it.mgdl } + ahead?.line?.flatMap { listOf(it.low, it.high) }.orEmpty()
                val yLo = minOf(50.0, (ys.minOrNull() ?: 60.0) - 10)
                val yHi = maxOf(220.0, (ys.maxOrNull() ?: 0.0) + 20)
                val xTicks = if (near) {
                    val first = Instant.ofEpochMilli(xr.first).atZone(zone).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli() + HOUR_MS
                    generateSequence(first) { it + HOUR_MS }.takeWhile { it <= xr.second }.map { XTick(it.toDouble(), fmtTime(it)) }.toList()
                } else {
                    (0..24 step 3).map { h -> XTick((from + h * HOUR_MS).toDouble(), if (h == 24) "" else "%02d:00".format(h), minor = h % 6 != 0) }
                }
                LineChart(
                    modifier = Modifier.fillMaxWidth().height(230.dp).padding(top = 6.dp),
                    xRange = xr.first.toDouble() to xr.second.toDouble(),
                    yRange = yLo to yHi,
                    xTicks = xTicks,
                    yTicks = Y_TICKS.filter { it in yLo..yHi },
                    band = 70.0 to 180.0,
                    gap = 31.0 * MIN_MS,
                    series = listOf(ChartSeries(viz.series[0], "血糖", shown.map { ChartPoint(it.ts.toDouble(), it.mgdl) })) +
                        listOfNotNull(ahead?.let { a -> ChartSeries(viz.series[1], "預測", a.line.map { it.chart() }, dashed = true, dotFrom = 1) }),
                    fan = ahead?.line?.map { it.fan() }.orEmpty(),
                    whiskers = near,
                    markers = meals.mapIndexed { i, m -> ChartMarker(m.meal.ts.toDouble(), "${i + 1}") { onOpenMeal(m.meal.id) } },
                    tooltip = { x, hits ->
                        listOf(fmtTime(x.toLong()) + if (hits.first().series.label == "預測") " 預測" else "") + "${fmtN(hits.first().point.y)} mg/dL"
                    },
                )
                if (s.dayReadings.isEmpty()) {
                    Text(
                        s.status.lastError?.let { "這天沒有血糖資料。同步錯誤：$it" }
                            ?: "這天沒有血糖資料。同步後會出現；更早的日子可以到「設定」匯入 LibreView CSV。",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (review != null) item { ReviewCard(review, s.dayReadings.filter { it.ts in from until to }.map { ChartPoint(it.ts.toDouble(), it.mgdl) }, from) }
        item { Text("這天吃了", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp, start = 2.dp)) }
        if (meals.isEmpty()) item {
            Text("還沒有紀錄。按右下角「＋」記錄。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
        }
        itemsIndexed(meals, key = { _, m -> m.meal.id }) { i, m -> MealListItem(i + 1, m) { onOpenMeal(m.meal.id) } }
    }

    if (picking) {
        val st = rememberDatePickerState(
            initialSelectedDateMillis = s.day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : androidx.compose.material3.SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    st.selectedDateMillis?.let { vm.setDay(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    picking = false
                }) { Text("確定") }
            },
            dismissButton = { TextButton(onClick = { vm.setDay(today); picking = false }) { Text("今天") } },
        ) { DatePicker(st) }
    }
}

@Composable
fun MealListItem(n: Int, m: MealRow, onClick: () -> Unit) {
    val r = m.response
    val viz = LocalViz.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Pin("$n")
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(m.meal.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (m.meal.kind.isNotEmpty()) { Chip(m.meal.kind); Spacer(Modifier.width(6.dp)) }
                    Text(
                        fmtTime(m.meal.ts) + (m.meal.carbs?.let { " · 醣類 ${fmtN(it)}g" } ?: ""),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            m.meal.photo?.let { PhotoThumb(it, 44.dp, Modifier.padding(end = 10.dp)) }
            Column(horizontalAlignment = Alignment.End) {
                when {
                    r.delta != null -> {
                        Text(signed(r.delta), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        val sub = if (m.inProgress) "進行中 · 餐後 ${(System.currentTimeMillis() - m.meal.ts) / MIN_MS} 分"
                        else "${r.minutesToPeak} 分到高峰 ${fmtN(r.peak)}"
                        Row {
                            Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (r.lowConfidence && !m.inProgress) Text(" ⚠", fontSize = 11.sp, color = viz.warn)
                        }
                    }
                    m.inProgress -> Text("等待資料…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Text("無血糖資料", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ForecastCard(v: ForecastView) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SectionCard {
        if (v.reason != null) {
            Text("目前不顯示預測", fontSize = 13.sp, color = muted)
            Text(v.reason, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 2.dp))
            v.t?.let { Text("最新讀值：${fmtDateTime(it)}", fontSize = 13.sp, color = muted) }
        } else {
            val head = v.head!!
            val t = v.t!!
            // A clock time: the minutes count from the last reading, which may be old.
            Text("${fmtTime(t + head.minutes * MIN_MS)} 大約", fontSize = 13.sp, color = muted)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(fmtN(head.point), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text("mg/dL", fontSize = 12.sp, color = muted, modifier = Modifier.padding(bottom = 6.dp))
                Spacer(Modifier.weight(1f))
                Text(v.trend.label, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp))
            }
            Text(
                "以 ${fmtTime(t)} 的讀值 ${fmtN(v.mgdl)} 推算 · 80% 區間 ${fmtN(head.low)}–${fmtN(head.high)}",
                fontSize = 13.sp, color = muted, modifier = Modifier.padding(bottom = 8.dp),
            )
            ForecastTiles(v.horizons)
            Text(
                "${modelName(v.kind)}。沒填醣類的餐以 30 g 計算。模型沒有用你的資料驗證過，不要拿來決定用藥。",
                fontSize = 12.sp, color = muted, modifier = Modifier.padding(top = 8.dp),
            )
        }
        ResearchNote()
    }
}

@Composable
private fun ReviewCard(v: ReviewView, actual: List<ChartPoint>, from: Long) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val viz = LocalViz.current
    SectionCard {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("預測回顧", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text("30 分鐘預測對照實際 · mg/dL", fontSize = 12.sp, color = muted)
        }
        if (v.reason != null) {
            Text(v.reason, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 6.dp))
        } else {
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 4.dp)) {
                Text("這天的預測和實際平均差 ", fontWeight = FontWeight.SemiBold)
                Text(fmt1(v.mae), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(" mg/dL", fontWeight = FontWeight.SemiBold)
            }
            val versus = if (v.better != 0.0) "比維持現值${if (v.better > 0) "少" else "多"} ${fmt1(Math.abs(v.better))} mg/dL" else "和維持現值差不多"
            Text("比較了 ${v.count} 筆，$versus", fontSize = 13.sp, color = muted)
            Spacer(Modifier.height(8.dp))
            TileGrid(listOf(Triple("維持現值平均差", fmt1(v.hold), "mg/dL"), Triple("落在 80% 區間", "${v.inside}", "%")), columns = 2)
            Legend(
                listOf(LegendItem("實際", viz.series[0]), LegendItem("30 分鐘前的預測", viz.series[1], dashed = true), LegendItem("80% 區間", viz.series[1], shade = true)),
                Modifier.padding(top = 8.dp),
            )
            val ys = actual.map { it.y } + v.line.flatMap { listOf(it.low, it.high) }
            val yLo = minOf(50.0, (ys.minOrNull() ?: 60.0) - 10)
            val yHi = maxOf(220.0, (ys.maxOrNull() ?: 0.0) + 10)
            LineChart(
                modifier = Modifier.fillMaxWidth().height(200.dp).padding(top = 6.dp),
                xRange = from.toDouble() to (from + DAY_MS).toDouble(),
                yRange = yLo to yHi,
                xTicks = (0..24 step 3).map { h -> XTick((from + h * HOUR_MS).toDouble(), if (h == 24) "" else "%02d:00".format(h), minor = h % 6 != 0) },
                yTicks = Y_TICKS.filter { it in yLo..yHi },
                band = 70.0 to 180.0,
                gap = 31.0 * MIN_MS,
                series = listOf(
                    ChartSeries(viz.series[0], "實際", actual),
                    ChartSeries(viz.series[1], "預測", v.line.map { it.chart() }, dashed = true),
                ),
                fan = v.line.map { it.fan() },
                fanGap = 31.0 * MIN_MS,
                whiskers = false,
                tooltip = { x, hits ->
                    listOf(fmtTime(x.toLong())) + hits.map { h ->
                        val range = v.line.firstOrNull { h.series.label == "預測" && it.x.toDouble() == h.point.x }?.let { "（${fmtN(it.low)}–${fmtN(it.high)}）" }.orEmpty()
                        "${h.series.label} ${fmtN(h.point.y)}$range"
                    }
                },
            )
            Text(
                "事後重算：每個時間點只用當時以前的讀值與餐點。事後補記的餐也會算入，所以可能和當時畫面顯示的不同。「維持現值」是猜 30 分鐘後和當下一樣。",
                fontSize = 12.sp, color = muted, modifier = Modifier.padding(top = 6.dp),
            )
        }
        ResearchNote()
    }
}

private fun fmt1(v: Double) = String.format(java.util.Locale.ROOT, "%.1f", v)
