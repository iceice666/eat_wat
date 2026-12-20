package app.eatwat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.eatwat.core.HOUR_MS
import app.eatwat.core.MIN_MS
import kotlin.math.abs
import kotlin.math.roundToLong

private const val SNAP_MS = 5 * MIN_MS

/** Forecast demo: replays the imported recording. Port of the web version's 預測展示 tab. */
@Composable
fun DemoScreen(vm: DemoViewModel, padding: PaddingValues) {
    val d by vm.ui.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { vm.stop() } } // leaving the tab stops the replay

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { ResearchNote(if (d.source.isNotEmpty()) "資料出處：${d.source}" else null) }
        if (!d.ready) {
            item { Text("沒有展示資料。到「設定」匯入 model.json 和 replay.json。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@LazyColumn
        }
        item { ReplayCard(d, vm) }
        d.state?.forecast?.let { p ->
            item {
                val t = d.state!!.t
                val truth: ((app.eatwat.core.HorizonValue) -> Double?)? = if (d.truth) ({ h -> realAt(d, t + h.minutes * MIN_MS) }) else null
                ForecastTiles(p.horizons, truth)
            }
        }
        if (d.canForecast) item { FoodCard(d, vm) }
    }
}

/** The real reading nearest to [target], within 7.5 minutes. */
private fun realAt(d: DemoUi, target: Long): Double? =
    d.state?.actual?.filter { abs(it.ts - target) <= 7.5 * MIN_MS }?.minByOrNull { abs(it.ts - target) }?.mgdl

@Composable
private fun ReplayCard(d: DemoUi, vm: DemoViewModel) {
    val viz = LocalViz.current
    val st = d.state
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(st?.let { "${demoStamp(it.t)}　${fmtN(it.readings.lastOrNull()?.mgdl)}" } ?: "血糖預測", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            st?.forecast?.let { Chip("30 分鐘趨勢 ${it.trend.label}") }
        }
        Text("mg/dL · 目標範圍 70–180", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (st != null) {
            val now = st.readings.last()
            val p = st.forecast
            val without = st.without
            val reach = maxOf(60, p?.horizons?.maxOf { it.minutes } ?: 0, without?.horizons?.maxOf { it.minutes } ?: 0)
            val actual = st.actual.filter { it.ts <= st.t + reach * MIN_MS }
            val series = buildList {
                add(ChartSeries(viz.series[0], "讀值", st.readings.map { ChartPoint(it.ts.toDouble(), it.mgdl) }))
                if (d.truth) add(ChartSeries(viz.ink, "真實值", listOf(ChartPoint(st.t.toDouble(), now.mgdl)) + actual.map { ChartPoint(it.ts.toDouble(), it.mgdl) }))
                if (without != null) add(forecastSeries(st.t, now.mgdl, without, viz.axisText, "不加這餐"))
                if (p != null) add(forecastSeries(st.t, now.mgdl, p, viz.series[1]))
            }
            val values = st.readings.map { it.mgdl } + forecastValues(p) + without?.horizons?.map { it.point }.orEmpty() +
                (if (d.truth) actual.map { it.mgdl } else emptyList())
            val yLo = minOf(50.0, values.minOf { it - 10 })
            val yHi = maxOf(220.0, values.maxOf { it + 20 })
            val x0 = st.t - 180 * MIN_MS
            val x1 = st.t + (reach + 5) * MIN_MS
            // Meals within 20 minutes of each other share one pin so the pins never overlap.
            val pins = mutableListOf<Pair<Long, Double>>()
            for (m in st.meals) {
                val prev = pins.lastOrNull()
                if (prev != null && m.ts - prev.first < 20 * MIN_MS) pins[pins.size - 1] = prev.first to prev.second + (m.carbs ?: 0.0)
                else pins += m.ts to (m.carbs ?: 0.0)
            }
            LineChart(
                modifier = Modifier.fillMaxWidth().height(260.dp).padding(top = 6.dp),
                xRange = x0.toDouble() to x1.toDouble(),
                yRange = yLo to yHi,
                xTicks = generateSequence(Math.floorDiv(x0 + HOUR_MS - 1, HOUR_MS) * HOUR_MS) { it + HOUR_MS }.takeWhile { it <= x1 }
                    .map { XTick(it.toDouble(), demoClock(it)) }.toList(),
                yTicks = Y_TICKS.filter { it in yLo..yHi },
                band = 70.0 to 180.0,
                gap = 31.0 * MIN_MS,
                series = series,
                fan = p?.let { forecastFan(st.t, now.mgdl, it) }.orEmpty(),
                vlines = listOf(VLine(st.t.toDouble(), "現在")),
                markers = pins.map { ChartMarker(it.first.toDouble(), "餐") } + listOfNotNull(st.typed?.let { ChartMarker(it.ts.toDouble(), "試") }),
                tooltip = { x, hits -> listOf(demoClock(x.toLong())) + hits.map { "${it.series.label} ${fmtN(it.point.y)}" } },
            )
            Text(
                buildString {
                    when {
                        !d.canForecast -> append("App 尚未支援這個模型格式，只顯示讀值。")
                        p == null -> append("這個時間點沒有預測。")
                        else -> {
                            append("目前模型：${modelName(p)}。")
                            if (p.kind == app.eatwat.core.PredictionKind.BASE && d.hasMealModel && d.preferMeal) append("近 2 小時沒有進食紀錄。")
                            st.typed?.let { append("已假設 ${demoClock(it.ts)} 吃下醣類 ${fmtN(it.carbs)}g；真實值是沒有這餐的原始紀錄。") }
                            if (without != null && without.kind != p.kind) append("兩條預測來自不同模型。")
                        }
                    }
                },
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
        val span = ((d.last - d.first) / MIN_MS).toFloat().coerceAtLeast(1f)
        Slider(
            value = ((d.t - d.first) / MIN_MS).toFloat().coerceIn(0f, span),
            onValueChange = { v -> vm.seek(d.first + ((v * MIN_MS) / SNAP_MS).roundToLong() * SNAP_MS) },
            valueRange = 0f..span,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::togglePlay) { Text(if (d.playing) "⏸ 暫停" else "▶ 播放") }
            Spacer(Modifier.weight(1f))
            if (d.hasMealModel) LabeledCheck("用餐後新模型", d.preferMeal, vm::setPreferMeal)
            LabeledCheck("顯示真實值", d.truth, vm::setTruth)
        }
    }
}

@Composable
private fun LabeledCheck(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label, fontSize = 13.sp)
    }
}

@Composable
private fun FoodCard(d: DemoUi, vm: DemoViewModel) {
    var text by rememberSaveable { mutableStateOf("") }
    var carbs by rememberSaveable(d.food) { mutableStateOf(d.food?.total?.toString() ?: "") }
    SectionCard {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("現在吃了什麼？", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text("測試功能", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            OutlinedTextField(
                text, { text = it }, singleLine = true, modifier = Modifier.weight(1f),
                placeholder = { Text("例：一碗白飯加珍奶半糖、水餃10顆、醣 45", fontSize = 13.sp) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { vm.estimate(text) }),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { vm.estimate(text) }) { Text("換算") }
        }
        d.food?.let { r ->
            val known = r.items.joinToString("、") { "${it.name} ×${fmtCount(it.count)}${it.unit}＝${it.carbs}g" }
            val msg = buildString {
                append(known.ifEmpty { "沒有認得的食物，可輸入「醣 45」這種格式" })
                if (r.unknown.isNotEmpty() && known.isNotEmpty()) append("；沒認得：${r.unknown.joinToString("、")}")
                if (r.items.isNotEmpty() && r.total == 0) append("；醣類 0 g，不當作一餐")
            }
            Text(msg, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            if (r.total > 0) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(
                    carbs, { carbs = it.filter(Char::isDigit).take(3) }, singleLine = true, label = { Text("醣類 g") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(110.dp),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.eat(carbs.toDoubleOrNull() ?: 0.0) }) { Text("在此時間點吃下") }
            }
        }
        if (d.eat != null) OutlinedButton(onClick = vm::clearMeal, modifier = Modifier.padding(top = 6.dp)) { Text("移除這餐") }
        Text(
            "醣類量由關鍵詞對照表粗估，可直接改數字。這餐只用於畫面試算，不會存檔。新模型前 30 分的升幅主要反映「有進食」，醣類量的差異在 45 分後較明顯。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

private fun fmtCount(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()
