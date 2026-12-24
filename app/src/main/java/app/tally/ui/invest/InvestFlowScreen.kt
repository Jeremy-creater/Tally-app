package app.tally.ui.invest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import app.tally.core.invest.CashKind
import app.tally.ui.theme.tabular
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 流水页（效果图 ⑩）：按月分组的全部交易，点一笔进记一笔页改删（[onEditTrade]）。每次进来都重读。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestFlowScreen(
    vm: InvestFlowViewModel,
    ledgerButton: @Composable () -> Unit,
    onEditTrade: (Long) -> Unit,
    onEditCash: (Long) -> Unit,
    onEditExchange: (Long) -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    LaunchedEffect(Unit) { vm.refresh() }
    val ui by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        modifier = Modifier.testTag(INVEST_FLOW_TAG),
        topBar = { TopAppBar(title = { ledgerButton() }) },
        bottomBar = bottomBar,
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            when {
                !ui.loaded -> {}
                ui.failed -> item { Notice("读取数据出错，流水暂时显示不了", onRetry = vm::refresh) }
                ui.months.isEmpty() -> {
                    if (ui.hasCash) item { FilterRow(ui.filter, vm::setFilter) }
                    item { Hint(if (ui.filter == FlowFilter.CASH) "还没有资金记录" else "还没有交易") }
                }
                else -> {
                    if (ui.hasCash) item { FilterRow(ui.filter, vm::setFilter) }
                    for (month in ui.months) {
                        item(key = month.title) { MonthHeader(month) }
                        items(month.items.size, key = { month.items[it].key }) { i ->
                            CardRow(first = i == 0, last = i == month.items.lastIndex) {
                                when (val item = month.items[i]) {
                                    is FlowItemUi.OfTrade -> TradeLine(item.row, onEditTrade)
                                    is FlowItemUi.OfCash -> CashLine(item.row, onEditCash)
                                    is FlowItemUi.OfExchange -> ExchangeLine(item.row, onEditExchange)
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            "买入显示花的钱，卖出显示拿回的钱（都已含手续费）",
                            Modifier.fillMaxWidth().padding(8.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 全部 / 买卖 / 资金 三个筛选。 */
@Composable
private fun FilterRow(current: FlowFilter, onPick: (FlowFilter) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in FlowFilter.entries) {
            FilterChip(selected = f == current, onClick = { onPick(f) }, label = { Text(f.label) })
        }
    }
}

/** 一条资金记录：转入的金额红色（兑换卡的转入也是红），转出、期初是默认色；徽标转入蓝、转出灰、期初黄。 */
@Composable
private fun CashLine(row: CashRowUi, onEdit: (Long) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onEdit(row.cashId) }.heightIn(min = RECORD_ROW_MIN_HEIGHT).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val (badge, color) = when (row.kind) {
            CashKind.IN -> "转入" to Color(0xFF4570E4)
            CashKind.OUT -> "转出" to Color(0xFF5B6472)
            CashKind.OPENING -> "期初" to Color(0xFFB8891D)
        }
        Text(
            badge,
            Modifier.background(color, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(row.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            row.amount,
            style = MaterialTheme.typography.bodyMedium.tabular(), fontWeight = FontWeight.SemiBold,
            color = if (row.kind == CashKind.IN) upColor() else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * 一笔兑换（效果图方案 B）：第一行 徽标 + 短标题（换入 USDT / 换出 USDT）+ 右对齐金额，第二行 时间·渠道，第三行 汇率和花费（窄屏上不互相挤）。
 * 人民币换成别的币徽标是“转入”（蓝），换回人民币是“转出”（灰），两边都不是人民币是“兑换”（绿）。点开进兑换编辑页。
 */
@Composable
private fun ExchangeLine(row: ExchangeFlowRowUi, onEdit: (Long) -> Unit) {
    val (badge, color) = when (row.kind) {
        ExchangeFlowKind.IN -> "转入" to Color(0xFF4570E4)
        ExchangeFlowKind.OUT -> "转出" to Color(0xFF5B6472)
        ExchangeFlowKind.SWAP -> "兑换" to Color(0xFF2E8B7A)
    }
    Column(
        Modifier.fillMaxWidth().clickable { onEdit(row.exchangeId) }.padding(vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                badge,
                Modifier.background(color, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
            )
            Text(
                row.title, Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
            Text(
                row.amount,
                style = MaterialTheme.typography.bodyMedium.tabular(), fontWeight = FontWeight.SemiBold, maxLines = 1,
                color = if (row.kind == ExchangeFlowKind.OUT) MaterialTheme.colorScheme.onSurface else upColor(),
            )
        }
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Text(row.sub, style = MaterialTheme.typography.bodySmall, color = muted)
        Text(row.detail, style = MaterialTheme.typography.bodySmall.tabular(), color = muted)
    }
}

/** 月份和笔数合成一项（读屏时一起读出来）。 */
@Composable
private fun MonthHeader(month: FlowMonthUi) {
    Row(
        Modifier.fillMaxWidth()
            .semantics(mergeDescendants = true) { heading() }
            .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(month.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(month.count, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
