package app.tally.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tally.ui.theme.tabular

/**
 * 环形图：每段的角度按万分比（basis points，合计 10000）画，不用另算比例；颜色按顺序对应 [colors]。
 * 中间写总额。纯展示，读屏只读中间的文字。
 */
@Composable
fun DonutChart(
    basisPoints: List<Int>,
    colors: List<Color>,
    centerLabel: String,
    centerValue: String,
    modifier: Modifier = Modifier,
    diameter: Dp = 180.dp,
    thickness: Dp = 30.dp,
) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(diameter).clearAndSetSemantics { }) {
            val stroke = thickness.toPx()
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(inset, inset)
            drawArc(track, 0f, 360f, useCenter = false, topLeft = topLeft, size = arcSize, style = Stroke(stroke))
            var start = -90f
            // 段和段之间留一条细缝；太细的段不留，免得缝把它吃掉
            val gap = if (basisPoints.count { it > 0 } > 1) 1.2f else 0f
            basisPoints.forEachIndexed { i, bp ->
                val sweep = bp * 360f / 10_000f
                if (sweep > 0f) {
                    val drawn = if (sweep > gap * 2) sweep - gap else sweep
                    drawArc(colors[i], start, drawn, useCenter = false, topLeft = topLeft, size = arcSize, style = Stroke(stroke))
                }
                start += sweep
            }
        }
        // 中间的总额不能压到环上：限制宽度，放不下就缩小字号
        Column(Modifier.width(diameter - thickness * 2 - 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(centerLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val style = MaterialTheme.typography.titleMedium.tabular()
            Text(
                centerValue,
                style = style,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
            )
        }
    }
}
