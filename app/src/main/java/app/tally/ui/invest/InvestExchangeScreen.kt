package app.tally.ui.invest

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.Tone
import app.tally.ui.theme.tabular

/** 打开着的面板：这次的会话号和在改哪一笔（null 是新增）。 */
data class ExchangePanelRequest(val session: Int, val editId: Long?)

/**
 * 兑换页（效果图 ⑧）：上面是各币种对的卡片，下面是按月分组的记录。[panel] 不为 null 时下方盖着“新增兑换 / 修改兑换”面板，
 * 底栏换成记账键盘。空页面上的按钮和底栏的“＋”走 [onAdd]，点一笔走 [onEdit]；存好、删掉或点“关闭”走 [onClose]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestExchangeScreen(
    vm: InvestExchangeViewModel,
    panel: ExchangePanelRequest?,
    onAdd: () -> Unit,
    onEdit: (Long) -> Unit,
    onClose: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    LaunchedEffect(Unit) { vm.refresh() }
    val list by vm.list.collectAsStateWithLifecycle()
    val state by vm.form.collectAsStateWithLifecycle()
    if (panel != null) LaunchedEffect(panel) { vm.open(panel.session, panel.editId) }
    // 还没换成这次的会话时，上一次的内容不画
    val form = state.takeIf { panel != null && it.session == panel.session }
    if (form?.done == true) LaunchedEffect(form.session) { onClose() }
    val focus = LocalFocusManager.current
    Scaffold(
        modifier = Modifier.testTag(INVEST_EXCHANGE_TAG),
        topBar = { TopAppBar(title = { Text("货币兑换") }) },
        bottomBar = {
            if (panel == null) {
                bottomBar()
            } else {
                TradeKeypad(
                    onKey = { focus.clearFocus(); vm.key(it) },
                    onNext = { focus.clearFocus(); vm.next() },
                    onSave = vm::save,
                    saveEnabled = form?.canSave == true,
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            Records(list, open = panel != null, onAdd = onAdd, onEdit = onEdit, onRetry = vm::refresh)
            if (form != null) {
                Panel(form, list.channels, vm, onClose, Modifier.align(Alignment.BottomCenter))
            }
        }
    }

    if (form?.confirmDelete == true) {
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            text = { Text("确定删除这笔兑换？") },
            confirmButton = { TextButton(onClick = vm::confirmDelete) { Text("删除") } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text("取消") } },
        )
    }
}

/** 卡片和列表。面板开着时（[open]）点不动，免得填到一半被别的记录顶掉。 */
@Composable
private fun Records(ui: ExchangeListUi, open: Boolean, onAdd: () -> Unit, onEdit: (Long) -> Unit, onRetry: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        when {
            !ui.loaded -> {}
            ui.failed -> item { Notice("读取数据出错，兑换记录暂时显示不了", onRetry = onRetry) }
            ui.months.isEmpty() -> item { Empty(showButton = !open, onAdd) }
            else -> {
                item { PairCards(ui.cards) }
                for (month in ui.months) {
                    item(key = month.title) { MonthTitle(month) }
                    items(month.rows.size, key = { month.rows[it].id }) { i ->
                        CardRow(first = i == 0, last = i == month.rows.lastIndex) {
                            ExchangeLine(month.rows[i], enabled = !open, onEdit)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Empty(showButton: Boolean, onAdd: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("还没有兑换记录", style = MaterialTheme.typography.bodyLarge)
            Text(
                "可以记 人民币⇄美元 这类换汇",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (showButton) Button(onClick = onAdd) { Text("新增兑换") }
        }
    }
}

/** 币种对卡片，横着排；最近用过的那张用主色。 */
@Composable
private fun PairCards(cards: List<ExchangeCardUi>) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((i, c) in cards.withIndex()) {
            Surface(
                Modifier.widthIn(min = 150.dp).testTag(INVEST_EXCHANGE_CARD_TAG).semantics(mergeDescendants = true) {},
                shape = RoundedCornerShape(16.dp),
                color = if (i == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(c.title, style = MaterialTheme.typography.labelMedium)
                    Text(c.net, style = MaterialTheme.typography.titleMedium.tabular(), fontWeight = FontWeight.Bold)
                    Text(c.amounts, style = MaterialTheme.typography.labelSmall.tabular())
                    Text(c.average, style = MaterialTheme.typography.labelSmall.tabular())
                }
            }
        }
    }
}

@Composable
private fun MonthTitle(month: ExchangeMonthUi) {
    Row(
        Modifier.fillMaxWidth()
            .testTag(INVEST_EXCHANGE_MONTH_TAG)
            .semantics(mergeDescendants = true) { heading() }
            .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(month.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(month.count, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ExchangeLine(row: ExchangeRowUi, enabled: Boolean, onEdit: (Long) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .testTag(INVEST_EXCHANGE_ROW_TAG)
            .clickable(enabled = enabled) { onEdit(row.id) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            Text(row.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(row.paid, style = MaterialTheme.typography.titleSmall.tabular(), color = toneColor(Tone.DOWN))
            Text(row.got, style = MaterialTheme.typography.titleSmall.tabular(), color = toneColor(Tone.UP))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Panel(
    ui: ExchangeFormUi,
    channels: List<String>,
    vm: InvestExchangeViewModel,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    val focus = LocalFocusManager.current
    fun select(side: ExchangeSide) {
        focus.clearFocus()
        vm.focus(side)
    }
    Surface(
        modifier.fillMaxWidth().testTag(INVEST_EXCHANGE_PANEL_TAG),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 12.dp,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ui.editingId == null) "新增兑换" else "修改兑换",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (ui.editingId != null && ui.loaded) {
                    TextButton(onClick = vm::requestDelete, enabled = ui.canSave) { Text("删除") }
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "关闭") }
            }
            AmountRow(
                "换出", ui.from, ui.fromAmount, selected = ui.side == ExchangeSide.FROM,
                tag = INVEST_EXCHANGE_FROM_TAG, currencyTag = INVEST_EXCHANGE_FROM_CURRENCY_TAG,
                onSelect = { select(ExchangeSide.FROM) },
                onCurrency = { vm.pickCurrency(ExchangeSide.FROM, it) },
            )
            // 交换按钮压在两行中间（效果图 ⑧），不另占一行
            Box(Modifier.fillMaxWidth().height(12.dp).zIndex(1f), contentAlignment = Alignment.Center) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLowest, shadowElevation = 2.dp, modifier = Modifier.requiredSize(36.dp)) {
                    IconButton(onClick = vm::swap) {
                        Icon(Icons.Filled.SwapVert, contentDescription = "交换换出和换入", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            AmountRow(
                "换入", ui.to, ui.toAmount, selected = ui.side == ExchangeSide.TO,
                tag = INVEST_EXCHANGE_TO_TAG, currencyTag = INVEST_EXCHANGE_TO_CURRENCY_TAG,
                onSelect = { select(ExchangeSide.TO) },
                onCurrency = { vm.pickCurrency(ExchangeSide.TO, it) },
            )
            Text(ui.rateText, style = MaterialTheme.typography.bodyMedium.tabular())
            for (line in ui.effectLines) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ui.message?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            var channelOpen by remember(ui.session) { mutableStateOf(false) }
            var noteOpen by remember(ui.session) { mutableStateOf(false) }
            // 有内容（改旧记录、从历史里选的）就展开着；展开以后清空也不收起
            if (ui.channel.isNotEmpty()) channelOpen = true
            if (ui.note.isNotEmpty()) noteOpen = true
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DateTimeChip(ui.timeText, vm::localDate, vm::localTime, vm::setDate, vm::setTime, Modifier.testTag(INVEST_EXCHANGE_TIME_TAG))
                AssistChip(
                    onClick = { focus.clearFocus(); channelOpen = !channelOpen || ui.channel.isNotEmpty() },
                    modifier = Modifier.testTag(INVEST_EXCHANGE_CHANNEL_CHIP_TAG),
                    label = {
                        Text(if (ui.channel.isEmpty()) "渠道" else "渠道：${ui.channel}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                )
                AssistChip(
                    onClick = { focus.clearFocus(); noteOpen = !noteOpen || ui.note.isNotEmpty() },
                    modifier = Modifier.testTag(INVEST_EXCHANGE_NOTE_CHIP_TAG),
                    label = { Text("备注") },
                )
            }
            if (channelOpen) {
                OutlinedTextField(
                    value = ui.channel,
                    onValueChange = vm::setChannel,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("渠道（可不填）") },
                    singleLine = true,
                )
            }
            if (channelOpen && channels.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (channel in channels) {
                        AssistChip(
                            onClick = { focus.clearFocus(); vm.setChannel(channel) },
                            modifier = Modifier.testTag(INVEST_EXCHANGE_CHANNEL_OPTION_TAG),
                            label = { Text(channel) },
                        )
                    }
                }
            }
            if (noteOpen) {
                OutlinedTextField(
                    value = ui.note,
                    onValueChange = vm::setNote,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("备注（可不填）") },
                    singleLine = true,
                )
            }
        }
    }
}

/** “换出 [CNY ▾] 10,000.00”：点这一行，键盘就填这一边。 */
@Composable
private fun AmountRow(
    label: String,
    currency: InvestCurrency,
    amount: String,
    selected: Boolean,
    tag: String,
    currencyTag: String,
    onSelect: () -> Unit,
    onCurrency: (InvestCurrency) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(
            Modifier.testTag(tag).clickable(onClick = onSelect).heightIn(min = 52.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box {
                AssistChip(
                    onClick = { open = true },
                    modifier = Modifier.testTag(currencyTag),
                    label = { Text(currency.code) },
                    trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                )
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for (c in InvestCurrency.entries) {
                        DropdownMenuItem(
                            text = { Text(c.code) },
                            onClick = { open = false; onCurrency(c) },
                            modifier = Modifier.testTag(INVEST_EXCHANGE_CURRENCY_OPTION_TAG),
                        )
                    }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (amount.isEmpty()) {
                    Text("填金额", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.outline)
                } else {
                    Text(grouped(amount), style = MaterialTheme.typography.titleLarge.tabular())
                }
            }
        }
    }
}
