package app.tally.ui.invest

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tally.core.invest.TradeType
import app.tally.ui.theme.tabular

/** 流水和交易记录里一行的最小高度：买卖、资金、兑换一致（F19-3），也够手指点。 */
internal val RECORD_ROW_MIN_HEIGHT = 52.dp

/**
 * 一笔买卖（F19-1）：第一行 [title] 和金额，第二行左边 [detail]、右边 [time]。
 * 第二行放不下时时间换到下一行，仍靠右，不截断。组合页、流水页、标的页共用。
 */
@Composable
internal fun TradeRecordRow(
    type: TradeType,
    title: String,
    amount: String,
    amountColor: Color,
    detail: String,
    time: String,
    onClick: () -> Unit,
) {
    val (badge, color) = when (type) {
        TradeType.BUY -> "入" to Color(0xFFC64C44)
        TradeType.SELL -> "出" to Color(0xFF5A9438)
        TradeType.DIVIDEND -> "红" to Color(0xFFB8891D)
        TradeType.CASH_DIVIDEND -> "息" to Color(0xFFB8891D)
        TradeType.OPENING -> "初" to OPENING_BADGE_COLOR
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = RECORD_ROW_MIN_HEIGHT).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(28.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
            Text(badge, style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    title,
                    Modifier.weight(1f).alignByBaseline(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    amount,
                    Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    color = amountColor,
                )
            }
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            SecondLine {
                Text(detail, style = MaterialTheme.typography.bodySmall.tabular(), color = muted)
                Text(time, style = MaterialTheme.typography.bodySmall.tabular(), color = muted, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** 第二行的两段字：放得下就左右分开排一行；放不下时第二段整个换到下一行靠右。第一段自己太长会折行。 */
@Composable
private fun SecondLine(content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxWidth()) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[1].measure(loose)
        val width = constraints.maxWidth
        val oneLine = start.width + 8.dp.roundToPx() + end.width <= width
        val height = if (oneLine) maxOf(start.height, end.height) else start.height + end.height
        layout(width, height) {
            start.placeRelative(0, 0)
            end.placeRelative(width - end.width, if (oneLine) 0 else start.height)
        }
    }
}
