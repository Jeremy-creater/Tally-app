package app.tally.ui.invest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.ui.manage.BackTopBar
import app.tally.ui.theme.tabular

/** 现金构成页的标记。 */
const val INVEST_CASH_BREAKDOWN_TAG = "investCashBreakdown"

/** 现金构成页（F16-6）：每个币种的余额由哪几项得到，和净转入的来源。 */
@Composable
fun InvestCashBreakdownScreen(vm: InvestCashBreakdownViewModel, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.refresh() }
    val ui by vm.state.collectAsStateWithLifecycle()
    androidx.compose.material3.Scaffold(
        modifier = Modifier.testTag(INVEST_CASH_BREAKDOWN_TAG),
        topBar = { BackTopBar("剩余资金构成", onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                !ui.loaded -> {}
                ui.failed -> Text("读取数据出错，暂时显示不了", color = MaterialTheme.colorScheme.error)
                !ui.hasCash -> Text("还没有资金记录。在“＋”里选“资金”记一笔转入，或在兑换里选“账本内”。")
                else -> {
                    for (c in ui.currencies) {
                        Box(c.title) {
                            for (line in c.lines) Line(line.label, line.amount)
                            Line("现金余额", c.balance, bold = true, error = c.negative)
                            if (c.negative) {
                                Text(
                                    "现金为负，可能是转入或期初资金没记全",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    Box(ui.principalTitle) { for (line in ui.principal) Line(line.label, line.amount) }
                    Text(
                        "每一项都是合计。要看具体哪几笔：买卖和转入转出在“流水”，兑换在“兑换”页。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Box(title: String, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun Line(label: String, amount: String, bold: Boolean = false, error: Boolean = false) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = if (bold) FontWeight.Bold else null)
        Text(
            amount,
            style = MaterialTheme.typography.bodyMedium.tabular(),
            fontWeight = if (bold) FontWeight.Bold else null,
            color = if (error) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
        )
    }
}
