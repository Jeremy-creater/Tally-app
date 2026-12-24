package app.tally.ui.home

import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryBadges
import app.tally.ui.components.CategoryBadge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tally.core.budget.BudgetOverview
import app.tally.core.budget.BudgetState
import app.tally.core.budget.BudgetStatus
import app.tally.core.money.AmountFormatter
import app.tally.ui.theme.AmountColors
import app.tally.ui.theme.tabular
import kotlin.math.abs

private fun money(cents: Long) = AmountFormatter.formatGrouped(cents)

/** 本月预算：总预算一大行加粗进度条，各分类预算各一小行。快用完变色，超支标红（同时有文字，不只靠颜色）。 */
@Composable
internal fun BudgetCard(overview: BudgetOverview, icons: Map<Long, String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("本月预算", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            overview.total?.let { TotalLine(it) }
            for (c in overview.categories) {
                CategoryLine(c.name, icons[c.categoryId] ?: CategoryIcons.FALLBACK, CategoryBadges.colorIndex(c.categoryId), c.status)
            }
        }
    }
}

@Composable
private fun stateColor(state: BudgetState): Color = when (state) {
    BudgetState.Normal -> MaterialTheme.colorScheme.primary
    BudgetState.Warn -> AmountColors.warning
    BudgetState.Over -> MaterialTheme.colorScheme.error
}

private fun stateText(status: BudgetStatus): String {
    val word = when (status.state) {
        BudgetState.Normal -> "已用"
        BudgetState.Warn -> "快用完"
        BudgetState.Over -> "超支"
    }
    return "$word ${status.percent}%"
}

private fun usedOfBudget(status: BudgetStatus) = "${money(status.usedCents)} / ${money(status.budgetCents)}"

@Composable
private fun Bar(status: BudgetStatus, height: Dp) {
    LinearProgressIndicator(
        progress = { status.percent.coerceAtMost(100).toInt() / 100f },
        modifier = Modifier.fillMaxWidth().height(height),
        color = stateColor(status.state),
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** “月预算剩余 X · 已用 N%”，下面是粗进度条和“总预算 已用 / 预算”。 */
@Composable
private fun TotalLine(status: BudgetStatus) {
    val left = status.remainingCents
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                (if (left < 0) "月预算超出 " else "月预算剩余 ") + money(abs(left)),
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Bold,
            )
            // “·”和百分比绑在一起换行
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stateText(status), style = MaterialTheme.typography.bodyMedium.tabular(), color = stateColor(status.state))
            }
        }
        Bar(status, 10.dp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text("总预算", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(usedOfBudget(status), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CategoryLine(name: String, icon: String, colorIndex: Int, status: BudgetStatus) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        // 一行放不下时，金额和百分比换到分类名下面
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(icon, colorIndex, size = 22.dp)
                Text(name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(usedOfBudget(status), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stateText(status), style = MaterialTheme.typography.labelSmall.tabular(), color = stateColor(status.state))
            }
        }
        Bar(status, 4.dp)
    }
}
