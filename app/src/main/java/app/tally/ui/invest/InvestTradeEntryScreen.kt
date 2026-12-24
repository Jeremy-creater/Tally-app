package app.tally.ui.invest

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.TradeType
import app.tally.ui.theme.tabular
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * 记一笔交易（效果图 ⑥ ⑰）：顶上 买入/卖出/分红；组合、时间；标的和“＋ 新标的”；数量、成交价、手续费
 * （点哪行填哪行）和合计；记完以后的持仓和成本；备注；下面是自带键盘：7–9/4–6/1–3/.0 00，右边 ⌫、下一项、保存。
 * [tradeId] 不为 null 时是改这一笔，右上角可以删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestTradeEntryScreen(
    vm: InvestTradeEntryViewModel,
    session: Int,
    onDone: () -> Unit,
    tradeId: Long? = null,
    /** 点顶上的“资金”：改去记转入、转出、期初资金（只在新记时有）。 */
    onCash: (() -> Unit)? = null,
    /** 顶上的“拍照识别”“选图片识别”（F20-1，只在新记时有）。 */
    scan: ScanEntry? = null,
) {
    LaunchedEffect(session) { vm.open(session, tradeId) }
    val ui by vm.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var costHelp by remember { mutableStateOf(false) }
    Scaffold(
        modifier = Modifier.testTag(INVEST_TRADE_ENTRY_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = { TypeSwitch(ui.type, vm::pickType, onCash.takeIf { ui.editingId == null }) },
                actions = {
                    if (ui.editingId != null && ui.loaded) {
                        TextButton(onClick = vm::requestDelete, enabled = ui.canSave) { Text("删除") }
                    }
                },
            )
        },
        bottomBar = {
            TradeKeypad(
                onKey = { focus.clearFocus(); vm.key(it) },
                onNext = { focus.clearFocus(); vm.next() },
                onSave = { vm.save(onDone) },
                saveEnabled = ui.canSave,
            )
        },
    ) { padding ->
        Column(
            // 打备注时系统键盘弹出来，内容缩到键盘上面，备注框滚得到
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (scan != null && tradeId == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { focus.clearFocus(); scan.takePhoto(ui.securityId) }, Modifier.weight(1f)) { Text("拍照识别") }
                    OutlinedButton(onClick = { focus.clearFocus(); scan.pickImages(ui.securityId) }, Modifier.weight(1f)) { Text("选图片识别") }
                }
            }
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ui.portfolio?.let { PortfolioPicker(it.name, ui.choosable, vm::pickPortfolio) }
                    DateTimeChip(ui.timeText, vm::localDate, vm::localTime, vm::setDate, vm::setTime, Modifier.testTag(INVEST_TIME_CHIP_TAG))
                }
                if (ui.type == TradeType.OPENING) {
                    Text("不能晚于现在", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ui.timeError?.let { ErrorText(it, Modifier.testTag(INVEST_TIME_ERROR_TAG)) }
            }
            if (ui.loaded && ui.portfolios.isEmpty()) Text("先建一个组合", style = MaterialTheme.typography.bodyLarge)
            if (ui.type.isDividend) DividendKindSwitch(ui.type) { focus.clearFocus(); vm.pickType(it) }
            ui.portfolio?.let { SecurityCard(it, ui.securityId, vm) }
            FieldsCard(ui, onFocus = { focus.clearFocus(); vm.focus(it) }, onCostHelp = { costHelp = true })
            if (ui.type == TradeType.OPENING) {
                TextButton(onClick = { vm.pickOpeningMode(!ui.openingByUnitPrice) }) {
                    Text(if (ui.openingByUnitPrice) "按总额填" else "按单价填")
                }
            }
            ui.feeHint?.let { Text(it, Modifier.testTag(INVEST_FEE_HINT_TAG), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (ui.preview != null || ui.displayPrice != null || ui.cashLine != null) PreviewCard(ui.preview, ui.displayPrice, ui.cashLine, ui.type)
            if (ui.type == TradeType.OPENING) OpeningNote()
            ui.laterOpeningWarning?.let { OpeningWarning(it) }
            ui.message?.let { ErrorText(it) }
            OutlinedTextField(
                value = ui.note,
                onValueChange = vm::setNote,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                label = { Text("备注（可不填）") },
                singleLine = true,
            )
        }
    }

    ui.newSecurity?.let { NewSecuritySheet(it, vm) }
    if (costHelp) CostHelpDialog { costHelp = false }
    if (ui.confirmDelete) {
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            text = { Text("确定删除这笔交易？") },
            confirmButton = { TextButton(onClick = { vm.confirmDelete(onDone) }) { Text("删除") } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text("取消") } },
        )
    }
}

@Composable
private fun ErrorText(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun PortfolioPicker(name: String, choices: List<PortfolioChoice>, onPick: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            modifier = Modifier.testTag(INVEST_PORTFOLIO_CHIP_TAG),
            label = { Text(name) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (p in choices) {
                DropdownMenuItem(
                    text = { Text(p.name) },
                    onClick = { open = false; onPick(p.id) },
                    modifier = Modifier.testTag(INVEST_PORTFOLIO_OPTION_TAG),
                )
            }
        }
    }
}

/** 时间按钮：先选日期，再选钟点。记一笔页和兑换面板共用。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateTimeChip(
    text: String,
    date: () -> LocalDate,
    time: () -> LocalTime,
    onDate: (LocalDate) -> Unit,
    onTime: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    AssistChip(onClick = { pickDate = true }, modifier = modifier, label = { Text(text) })

    if (pickDate) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = date().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { onDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    pickDate = false
                    pickTime = true
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("取消") } },
        ) { DatePicker(picker) }
    }
    if (pickTime) {
        val now = time()
        val picker = rememberTimePickerState(initialHour = now.hour, initialMinute = now.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            text = { TimePicker(picker) },
            confirmButton = { TextButton(onClick = { onTime(picker.hour, picker.minute); pickTime = false }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SecurityCard(portfolio: PortfolioChoice, selected: Long?, vm: InvestTradeEntryViewModel) {
    Card {
        Column(Modifier.padding(16.dp)) {
            Text("标的", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (s in portfolio.securities) {
                    FilterChip(
                        selected = s.id == selected,
                        onClick = { vm.pickSecurity(s.id) },
                        label = {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(s.name)
                                if (s.code.isNotEmpty()) Text(s.code, style = MaterialTheme.typography.labelSmall)
                            }
                        },
                    )
                }
                AssistChip(onClick = vm::startNewSecurity, label = { Text("＋ 新标的") })
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) =
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, content = content)

@Composable
private fun FieldsCard(ui: TradeEntryUi, onFocus: (TradeField) -> Unit, onCostHelp: () -> Unit) {
    Card {
        Column(Modifier.padding(horizontal = 16.dp)) {
            for ((i, f) in ui.fields.withIndex()) {
                if (i > 0) HorizontalDivider()
                FieldRow(
                    f.label(ui.type),
                    grouped(ui.value(f)),
                    selected = f == ui.field,
                    onClick = { onFocus(f) },
                    hint = f.hint(ui.type),
                    help = if (f == TradeField.COST || (f == TradeField.PRICE && ui.type == TradeType.OPENING)) onCostHelp else null,
                )
                ui.fieldErrors[f]?.let { ErrorText(it, Modifier.padding(bottom = 6.dp).testTag(investFieldErrorTag(f))) }
            }
            if (!ui.type.isDividend) {
                HorizontalDivider()
                TotalRow(ui.type, ui.total, ui.portfolio?.currency)
            }
        }
    }
}

/** 正在填的数字，整数部分加千分位（“5000.50” → “5,000.50”）；只影响显示。 */
internal fun grouped(typed: String): String {
    val dot = typed.indexOf('.').takeIf { it >= 0 } ?: typed.length
    return typed.substring(0, dot).reversed().chunked(3).joinToString(",").reversed() + typed.substring(dot)
}

@Composable
private fun TotalRow(type: TradeType, total: Long?, currency: InvestCurrency?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (type) {
                TradeType.SELL -> "合计拿回"
                TradeType.OPENING -> "合计成本（含手续费）"
                else -> "合计花费"
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            if (total == null || currency == null) "—" else InvestFormat.plain(total, currency),
            style = MaterialTheme.typography.titleLarge.tabular(),
        )
    }
}

@Composable
private fun PreviewCard(text: String?, displayPrice: String?, cashLine: String?, type: TradeType) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            text?.let { Text(it, style = MaterialTheme.typography.bodyMedium.tabular()) }
            displayPrice?.let { Text(it, style = MaterialTheme.typography.bodyMedium.tabular()) }
            cashLine?.let { Text(it, style = MaterialTheme.typography.bodyMedium.tabular()) }
            if (type == TradeType.DIVIDEND) Text("分红不花钱，所以成本被摊薄", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewSecuritySheet(form: NewSecurityUi, vm: InvestTradeEntryViewModel) {
    ModalBottomSheet(
        onDismissRequest = vm::cancelNewSecurity,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("新标的", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(form.name, vm::editNewName, Modifier.fillMaxWidth(), label = { Text("名称") }, singleLine = true)
            OutlinedTextField(form.code, vm::editNewCode, Modifier.fillMaxWidth(), label = { Text("代码（可不填）") }, singleLine = true)
            form.message?.let { ErrorText(it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = vm::cancelNewSecurity) { Text("取消") }
                TextButton(onClick = vm::addSecurity, enabled = !form.saving) { Text("添加") }
            }
        }
    }
}

private fun TradeField.label(type: TradeType): String = when (this) {
    TradeField.QUANTITY -> when (type) {
        TradeType.DIVIDEND -> "多得份额"
        TradeType.OPENING -> "持仓数量"
        else -> "数量"
    }
    TradeField.PRICE -> if (type == TradeType.OPENING) "成本价（单价）" else "成交价"
    TradeField.FEE -> if (type == TradeType.OPENING) "累计手续费" else "手续费"
    TradeField.COST -> "持仓成本"
    TradeField.AMOUNT -> "到账金额"
}

private fun TradeField.hint(type: TradeType): String? = when {
    this == TradeField.COST -> "总额，不含手续费"
    this == TradeField.AMOUNT -> "扣税后实际到账的钱"
    this == TradeField.PRICE && type == TradeType.OPENING -> "每份的成本价，最多 8 位小数"
    this == TradeField.FEE && type == TradeType.OPENING -> "可不填"
    else -> null
}

/** 记一笔页某一项下面的错误提示，测试按它找。 */
fun investFieldErrorTag(field: TradeField): String = "investFieldError_${field.name}"

/** 期初页的手续费提示，测试按它找。 */
const val INVEST_FEE_HINT_TAG = "investFeeHint"

/** 补录早于期初的软提醒，测试按它找。 */
const val INVEST_OPENING_WARNING_TAG = "investOpeningWarning"

@Composable
private fun OpeningNote() {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(
            "“期初”= 这个日期之前的所有历史，合并成一条。之后的交易照常用“买入/卖出”逐笔记。",
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun OpeningWarning(text: String) {
    Surface(
        Modifier.fillMaxWidth().testTag(INVEST_OPENING_WARNING_TAG),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

/** “持仓成本”旁边的“？”点开的说明（效果图 ⑤）：两种填法各举同一个例子。 */
@Composable
private fun CostHelpDialog(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("持仓成本填哪个数？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("例：2026 年买了 1,000 份花 3,000 元，卖了 400 份拿回 1,400 元。现在剩 600 份。", style = MaterialTheme.typography.bodyMedium)
                HelpOption(
                    "只算剩下的：1,800.00",
                    "填现在还持有的这部分的成本。= 3,000 × 600 ÷ 1,000。浮动盈亏只反映剩下 600 份，历史上卖出赚的不算。",
                )
                HelpOption(
                    "总花费 − 卖出拿回：1,600.00",
                    "填净投入。= 3,000 − 1,400。已经赚到的 200 也会进浮动盈亏，摊薄成本更低。",
                )
                Text("两种都行，看你想怎么看盈亏。保存后可以随时改。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("知道了") } },
    )
}

@Composable
private fun HelpOption(title: String, body: String) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun TypeSwitch(current: TradeType, onPick: (TradeType) -> Unit, onCash: (() -> Unit)?) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp),
    ) {
        for ((type, label) in listOf(TradeType.BUY to "买入", TradeType.SELL to "卖出", TradeType.DIVIDEND to "分红", TradeType.OPENING to "期初")) {
            // “分红”页签同时代表份额分红和现金分红；已经在现金上时再点不换回份额
            val selected = type == current || (type == TradeType.DIVIDEND && current.isDividend)
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .selectable(selected = selected, role = Role.Tab, onClick = { if (!selected) onPick(type) })
                    .padding(horizontal = if (onCash != null) 9.dp else 14.dp, vertical = 6.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onCash != null) {
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .selectable(selected = false, role = Role.Tab, onClick = onCash)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
            ) {
                Text("资金", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val TradeType.isDividend: Boolean get() = this == TradeType.DIVIDEND || this == TradeType.CASH_DIVIDEND

/** 选了“分红”后再分：份额分红（多得份数）还是现金分红（钱到账）。 */
@Composable
private fun DividendKindSwitch(current: TradeType, onPick: (TradeType) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((type, label) in listOf(TradeType.DIVIDEND to "份额", TradeType.CASH_DIVIDEND to "现金")) {
            FilterChip(selected = type == current, onClick = { onPick(type) }, label = { Text(label) })
        }
    }
}

@Composable
private fun FieldRow(
    label: String,
    value: String,
    selected: Boolean,
    onClick: () -> Unit,
    hint: String? = null,
    help: (() -> Unit)? = null,
) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 52.dp).clickable(onClick = onClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                hint?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(value, style = MaterialTheme.typography.titleLarge.tabular(), color = color)
        }
        if (help != null) {
            IconButton(onClick = help, Modifier.semantics { contentDescription = "成本怎么填" }) { Text("?", style = MaterialTheme.typography.titleMedium) }
        }
    }
    if (selected) HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.primary)
}

private val KEY_HEIGHT = 50.dp

/**
 * 记一笔交易的键盘（效果图 ⑥）；填现价时也用（效果图 ⑭），只有一项所以没有“下一项”（[onNext] 为 null，那一格空着）；
 * 批量更新现价页上这两个键叫“下一个”“完成”（效果图 ⑦）。
 */
@Composable
internal fun TradeKeypad(
    onKey: (String) -> Unit,
    onNext: (() -> Unit)?,
    onSave: () -> Unit,
    saveEnabled: Boolean,
    nextLabel: String = "下一项",
    saveLabel: String = "保存",
) {
    val rows = listOf(listOf("7", "8", "9"), listOf("4", "5", "6"), listOf("1", "2", "3"), listOf(".", "0", "00"))
    Surface(Modifier.fillMaxWidth().testTag(INVEST_KEYPAD_TAG), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.navigationBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (row in rows) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (k in row) Key(k, onClick = { onKey(k) })
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row { Key("⌫", onClick = { onKey("⌫") }) }
                Row { if (onNext == null) Spacer(Modifier.height(KEY_HEIGHT)) else Key(nextLabel, onClick = onNext) }
                Button(
                    onClick = onSave,
                    enabled = saveEnabled,
                    modifier = Modifier.fillMaxWidth().height(KEY_HEIGHT * 2 + 6.dp),
                    shape = RoundedCornerShape(12.dp),
                ) { Text(saveLabel, style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
private fun RowScope.Key(label: String, onClick: () -> Unit) {
    Box(
        Modifier.weight(1f).height(KEY_HEIGHT).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (label == "⌫") {
            Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "退格")
        } else {
            Text(label, style = MaterialTheme.typography.titleLarge.tabular())
        }
    }
}
