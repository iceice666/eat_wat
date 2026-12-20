package app.eatwat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.eatwat.core.HorizonValue
import app.eatwat.core.ViewPoint
import app.eatwat.core.MIN_MS
import app.eatwat.core.Prediction
import app.eatwat.core.PredictionKind
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

const val RESEARCH_NOTE = "研究展示，非醫療用途"

// Replay timestamps are local wall-clock time encoded as UTC: format them as UTC.
private fun utc(ts: Long) = Instant.ofEpochMilli(ts).atZone(ZoneOffset.UTC)

fun demoClock(ts: Long): String = utc(ts).let { String.format(Locale.ROOT, "%02d:%02d", it.hour, it.minute) }

fun demoStamp(ts: Long): String = utc(ts).let { "${it.monthValue}/${it.dayOfMonth} ${demoClock(ts)}" }

fun modelName(kind: PredictionKind): String =
    if (kind == PredictionKind.MEAL) "餐後新模型（15–120 分）" else "原本模型（15／30／60 分）"

fun modelName(p: Prediction): String = modelName(p.kind)

/** The forecast line from the current reading through each horizon, and its 80% interval. */
fun forecastSeries(t: Long, now: Double, p: Prediction, color: Color, label: String = "預測"): ChartSeries =
    ChartSeries(color, label, listOf(ChartPoint(t.toDouble(), now)) + p.horizons.map { ChartPoint((t + it.minutes * MIN_MS).toDouble(), it.point) }, dashed = true, dotFrom = 1)

fun forecastFan(t: Long, now: Double, p: Prediction): List<FanPoint> =
    listOf(FanPoint(t.toDouble(), now, now)) + p.horizons.map { FanPoint((t + it.minutes * MIN_MS).toDouble(), it.low, it.high) }

/** Lowest and highest value a forecast needs on the y axis. */
fun forecastValues(p: Prediction?): List<Double> = p?.horizons?.flatMap { listOf(it.low, it.high) }.orEmpty()

/** One tile per horizon: value, interval and, when given, the real reading. */
@Composable
fun ForecastTiles(horizons: List<HorizonValue>, truth: ((HorizonValue) -> Double?)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        horizons.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { h ->
                    Column(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("${h.minutes} 分鐘後", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtN(h.point), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Text("區間 ${fmtN(h.low)}–${fmtN(h.high)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (truth != null) Text("真實 ${fmtN(truth(h))}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                repeat(3 - row.size) { androidx.compose.foundation.layout.Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
fun ResearchNote(extra: String? = null) {
    val warn = LocalViz.current.warn
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = warn)) { append(RESEARCH_NOTE) }
            extra?.let { withStyle(SpanStyle(color = muted)) { append("　$it") } }
        },
        fontSize = 12.sp, modifier = Modifier.padding(horizontal = 2.dp),
    )
}

fun ViewPoint.chart() = ChartPoint(x.toDouble(), y)

fun ViewPoint.fan() = FanPoint(x.toDouble(), low, high)

/** One legend entry: a solid or dashed line, or the shaded interval. */
data class LegendItem(val label: String, val color: Color, val dashed: Boolean = false, val shade: Boolean = false)

@Composable
fun Legend(items: List<LegendItem>, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        items.forEach { item ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (item.shade) {
                    androidx.compose.foundation.layout.Box(Modifier.size(width = 14.dp, height = 9.dp).background(item.color.copy(alpha = 0.16f)))
                } else {
                    Canvas(Modifier.size(width = 16.dp, height = 3.dp)) {
                        drawLine(
                            item.color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height,
                            pathEffect = if (item.dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null,
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Text(item.label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

