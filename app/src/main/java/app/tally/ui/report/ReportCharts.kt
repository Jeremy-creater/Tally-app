package app.tally.ui.report

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tally.core.money.AmountFormatter
import app.tally.core.stats.BarScale
import app.tally.core.stats.Report
import app.tally.ui.theme.tabular
import java.time.LocalDate

private val TREND_HEIGHT = 110.dp
private val HISTORY_HEIGHT = 80.dp

/** 没选中的柱子：主色调淡。 */
@Composable
private fun paleBar(): Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)

/** 柱子本身。[height] 是千分比；有金额的至少露出一点。 */
@Composable
private fun Bar(height: Int, full: Dp, color: Color, maxWidth: Dp, fraction: Float) {
    val h = if (height == 0) 0.dp else (full * (height / 1000f)).coerceAtLeast(2.dp)
    Box(
        Modifier.widthIn(max = maxWidth).fillMaxWidth(fraction).height(h)
            .background(color, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 1.dp, bottomEnd = 1.dp)),
    )
}

/** 把内容水平对准第 [index] 个格子（共 [count] 格）的中间，靠边时不出界。 */
private fun Modifier.overColumn(index: Int, count: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0))
    val center = constraints.maxWidth * (index + 0.5f) / count
    val x = (center - placeable.width / 2f).toInt().coerceIn(0, (constraints.maxWidth - placeable.width).coerceAtLeast(0))
    layout(constraints.maxWidth, placeable.height) { placeable.place(x, 0) }
}

/** 趋势柱状图：整列都能点；标出一根（点过的，否则最高的）的日期和金额。 */
@Composable
internal fun TrendChart(report: Report, selected: Int?, onSelect: (Int) -> Unit) {
    val trend = report.trend
    val heights = BarScale.heights(trend.map { it.cents })
    val marked = selected ?: report.highestIndex
    Column(Modifier.fillMaxWidth()) {
        marked?.let { i ->
            val b = trend[i]
            Text(
                "${ReportText.bucketLabel(b, report.trendUnit, report.period)} ${ReportText.money(b.cents)}",
                Modifier.overColumn(i, trend.size).testTag("trend-label"),
                style = MaterialTheme.typography.labelMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        Row(Modifier.fillMaxWidth().height(TREND_HEIGHT).padding(top = 4.dp)) {
            trend.forEachIndexed { i, b ->
                val spoken = "${ReportText.bucketSpoken(b, report.trendUnit, report.period)} ${ReportText.money(b.cents)}"
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .selectable(selected = i == marked, onClick = { onSelect(i) })
                        .semantics { contentDescription = spoken }
                        .testTag("trend-bar"),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val color = if (i == marked) MaterialTheme.colorScheme.primary else paleBar()
                    Bar(heights[i], TREND_HEIGHT - 4.dp, color, 24.dp, 0.65f)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Axis(ReportText.axis(trend, report.trendUnit, report.period), trend.size)
    }
}

/** 横轴文字：每个对准它那一列的中间。读屏不读（柱子本身读日期）。 */
@Composable
private fun Axis(labels: List<Pair<Int, String>>, count: Int) {
    Layout(
        content = {
            for ((_, text) in labels) {
                Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clearAndSetSemantics { },
    ) { measurables, constraints ->
        val placed = measurables.map { it.measure(Constraints()) }
        val width = constraints.maxWidth
        layout(width, placed.maxOfOrNull { it.height } ?: 0) {
            var free = 0
            placed.forEachIndexed { i, p ->
                val center = width * (labels[i].first + 0.5f) / count
                val x = (center - p.width / 2f).toInt().coerceIn(0, (width - p.width).coerceAtLeast(0))
                // 挤在一起时跳过后面那个
                if (x >= free) {
                    p.place(x, 0)
                    free = x + p.width + 2
                }
            }
        }
    }
}

/** 最近 6 期：柱子上是整元金额，所选的那期（最右）突出。 */
@Composable
internal fun HistoryChart(report: Report, today: LocalDate) {
    val history = report.history
    val heights = BarScale.heights(history.map { it.cents })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        history.forEachIndexed { i, t ->
            val current = t.period == report.period
            val spoken = ReportText.historySpoken(t)
            Column(
                Modifier.weight(1f).clearAndSetSemantics {
                    testTag = "history-bar"
                    contentDescription = spoken
                },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val style = MaterialTheme.typography.labelMedium.tabular()
                Text(
                    AmountFormatter.formatWholeYuan(t.cents),
                    style = style,
                    color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                    autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
                )
                Spacer(Modifier.height(4.dp))
                Bar(heights[i], HISTORY_HEIGHT, if (current) MaterialTheme.colorScheme.primary else paleBar(), 28.dp, 0.7f)
                Spacer(Modifier.height(4.dp))
                Text(
                    ReportText.historyLabel(t, today),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
