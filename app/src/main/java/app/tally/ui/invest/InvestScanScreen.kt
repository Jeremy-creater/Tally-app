package app.tally.ui.invest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.TradeType
import app.tally.core.invest.scan.AmountCheck
import app.tally.core.invest.scan.ReviewFlag
import app.tally.core.invest.scan.SecurityPick
import app.tally.ledger.LedgerContainer
import app.tally.ui.theme.tabular
import java.time.LocalTime

const val INVEST_SCAN_SAVE_TAG = "investScanSave"
const val INVEST_SCAN_TIME_TAG = "investScanTime"
const val INVEST_SCAN_QTY_TAG = "investScanQty"
const val INVEST_SCAN_TYPE_TAG = "investScanType"
const val INVEST_SCAN_PORTFOLIO_TAG = "investScanPortfolio"

fun investScanRowTag(index: Int): String = "investScanRow_$index"

fun investScanCheckTag(index: Int): String = "investScanCheck_$index"

/** 测试换成固定输出的假识别引擎；正式运行一直是 null。 */
internal var scanEngineOverride: ScanEngine? = null

/**
 * 识别图片录入的入口：认 [images]，核对后记进 [ledger]。
 * 每次新的一批图用一个新的 [session]（[app.tally.ui.FormSessions.next]）；同一个号重进时保留改到一半的内容。
 * 存完或用户返回调 [onClose]；一笔都没认出时点“返回手动记”调 [onManual]。
 */
@Composable
fun InvestScanRoute(
    ledger: LedgerContainer,
    session: Int,
    images: List<ScanImage>,
    onClose: () -> Unit,
    onManual: () -> Unit,
    /** 这一批图都读过了（认出、没认出或读失败）：缓存的照片可以删了。 */
    onLoaded: () -> Unit = {},
    /** 拍照或选图时记一笔页上选着的标的（F20-24）。 */
    selectedSecurityId: Long? = null,
) {
    val assets = LocalContext.current.applicationContext.assets
    val vm = viewModel(key = "investScan-${ledger.id}") {
        InvestScanViewModel(ledger.invest, ledger.clock, ledger.zone, scanEngineOverride ?: assetScanEngine(assets), createSavedStateHandle())
    }
    // 要排在页面前面：页面看到的必须已经是这一批的状态
    LaunchedEffect(session) { vm.start(session, images, selectedSecurityId) }
    val ui by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(ui.session, ui.phase) {
        if (ui.session == session && ui.phase != ScanPhase.IDLE && ui.phase != ScanPhase.READING) onLoaded()
    }
    InvestScanScreen(vm, onClose, onManual)
}

/** 核对页和单笔修改页（效果图 invest-import ② ③）。 */
@Composable
fun InvestScanScreen(vm: InvestScanViewModel, onClose: () -> Unit, onManual: () -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable(ui.session) { mutableStateOf<Int?>(null) }
    val row = ui.rows.firstOrNull { it.id == editing }
    val leave = { vm.discard(); onClose() }
    BackHandler { if (row != null) editing = null else leave() }
    LaunchedEffect(ui.phase) { if (vm.state.value.phase == ScanPhase.DONE) onClose() }
    if (row != null) {
        EditPage(vm, ui, row, onBack = { editing = null })
    } else {
        ListPage(vm, ui, onOpen = { editing = it }, onBack = leave, onManual = { vm.discard(); onManual() })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, onBack: () -> Unit, bottomBar: @Composable () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                title = { Text(title) },
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
private fun ListPage(vm: InvestScanViewModel, ui: ScanUi, onOpen: (Int) -> Unit, onBack: () -> Unit, onManual: () -> Unit) {
    Page(
        title = if (ui.rows.isEmpty()) "识别图片" else "认出 ${ui.rows.size} 笔",
        onBack = onBack,
        bottomBar = {
            if (ui.rows.isNotEmpty()) {
                Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    ui.message?.let { ErrorLine(it) }
                    Button(
                        onClick = vm::save,
                        enabled = ui.saveCount > 0 && !ui.saving,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(INVEST_SCAN_SAVE_TAG),
                    ) { Text("保存 ${ui.saveCount} 笔") }
                }
            }
        },
    ) {
        ui.notice?.let { ErrorLine(it) }
        when {
            ui.phase == ScanPhase.READING -> Column(
                Modifier.fillMaxWidth().padding(top = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator()
                Text("正在识别第 ${ui.current.coerceAtLeast(1)} 张，共 ${ui.total} 张")
            }
            ui.phase == ScanPhase.REVIEW && ui.rows.isEmpty() -> {
                Text(ui.message ?: "没认出交易记录", style = MaterialTheme.typography.titleMedium)
                Text(
                    "能认的是订单详情、定投计划、成交记录这几种页面。图要清楚、端正，也可以手动记。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = onManual) { Text("返回手动记") }
            }
            ui.rows.isNotEmpty() -> {
                ui.rows.forEachIndexed { i, row -> RowCard(vm, row, i, error = row.id == ui.errorRow, onOpen = { onOpen(row.id) }) }
                Text(
                    "点某一笔可修改。合计里含手续费（有的话）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RowCard(vm: InvestScanViewModel, row: ScanRowUi, index: Int, error: Boolean, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().testTag(investScanRowTag(index)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = if (error) BorderStroke(2.dp, MaterialTheme.colorScheme.error) else null,
    ) {
        Row(Modifier.padding(end = 16.dp, top = 4.dp, bottom = 10.dp)) {
            Checkbox(row.checked, { vm.setChecked(row.id, it) }, Modifier.testTag(investScanCheckTag(index)))
            Column(Modifier.weight(1f).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row {
                    Text(row.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(
                        row.total,
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        color = if (row.checked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.detail, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.tabular(), color = muted)
                    Text(row.timeText, style = MaterialTheme.typography.bodySmall.tabular(), color = muted)
                }
                if (row.tags.isNotEmpty() || row.needsPortfolio) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.tags.forEach { Tag(it) }
                        if (row.needsPortfolio) {
                            Choice(row.portfolioOptions, onPick = { vm.pickPortfolio(row.id, it) }) { open -> Tag("选组合 ▾", open) }
                        }
                    }
                }
                row.problems.forEach { ErrorLine(it) }
            }
        }
    }
}

@Composable
private fun Tag(text: String, onClick: (() -> Unit)? = null) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

/** [anchor] 被点时弹出 [options]。 */
@Composable
private fun Choice(
    options: List<ScanOption>,
    onPick: (Long) -> Unit,
    extra: Pair<String, () -> Unit>? = null,
    anchor: @Composable (open: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        anchor { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(o.label) }, onClick = { open = false; onPick(o.id) }) }
            extra?.let { (label, run) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; run() }) }
        }
    }
}

@Composable
private fun ErrorLine(text: String) =
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

@Composable
private fun EditPage(vm: InvestScanViewModel, ui: ScanUi, row: ScanRowUi, onBack: () -> Unit) {
    val draft = row.draft
    val dividend = draft.type == TradeType.DIVIDEND
    Page(
        title = "修改这一笔",
        onBack = onBack,
        bottomBar = {
            Button(
                onClick = onBack,
                modifier = Modifier.navigationBarsPadding().fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
            ) { Text("改好了") }
        },
    ) {
        row.crop?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = "原图这一笔",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
            )
        }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Line("类型") { TypeChoice(vm, row) }
                HorizontalDivider()
                Line("标的") {
                    Choice(
                        row.securityOptions,
                        onPick = { vm.pickSecurity(row.id, it) },
                        extra = "＋ 新标的" to { vm.newSecurity(row.id) },
                    ) { open -> Value("${row.securityLabel} ▾", Modifier.clickable(onClick = open)) }
                }
                (draft.security as? SecurityPick.New)?.let { new ->
                    OutlinedTextField(new.name, { vm.setNewName(row.id, it) }, Modifier.fillMaxWidth(), label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(new.code.orEmpty(), { vm.setNewCode(row.id, it) }, Modifier.fillMaxWidth(), label = { Text("代码（可不填）") }, singleLine = true)
                }
                HorizontalDivider()
                Line("组合") {
                    if (draft.security is SecurityPick.New) {
                        Choice(row.portfolioOptions, onPick = { vm.pickPortfolio(row.id, it) }) { open ->
                            Value("${row.portfolioName ?: "请选择"} ▾", Modifier.testTag(INVEST_SCAN_PORTFOLIO_TAG).clickable(onClick = open))
                        }
                    } else {
                        Value(row.portfolioName ?: "—")
                    }
                }
                HorizontalDivider()
                Line("时间") {
                    DateTimeChip(
                        row.fullTime,
                        date = { draft.date ?: ui.today },
                        time = { draft.time ?: row.result.dateOnlyTime },
                        onDate = { vm.setDate(row.id, it) },
                        onTime = { hour, minute -> vm.setTime(row.id, LocalTime.of(hour, minute)) },
                        modifier = Modifier.testTag(INVEST_SCAN_TIME_TAG),
                    )
                }
                HorizontalDivider()
                Line(if (dividend) "多得份额" else "数量") {
                    NumberField(draft.quantity, { vm.setQuantity(row.id, it) }, Modifier.testTag(INVEST_SCAN_QTY_TAG))
                }
                if (!dividend) {
                    HorizontalDivider()
                    Line("成交价") { NumberField(row.result.price, { vm.setPrice(row.id, it) }) }
                    HorizontalDivider()
                    Line("手续费") { NumberField(row.result.fee, { vm.setFee(row.id, it) }, hint = "可不填") }
                    HorizontalDivider()
                    Line(if (draft.type == TradeType.SELL) "合计拿回" else "合计花费") {
                        Value(row.result.totalMinor?.let { InvestFormat.plain(it, draft.currency) } ?: "—")
                    }
                }
            }
        }
        when (row.result.amountCheck) {
            AmountCheck.MATCH -> Text("和图上金额一致 ✓", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AmountCheck.MISMATCH -> ErrorLine("和图上金额对不上，请核对")
            AmountCheck.NOT_CHECKED -> Unit
        }
        (row.result.flags - ReviewFlag.AMOUNT_MISMATCH).forEach { ErrorLine(it.message) }
        row.result.problems.forEach { ErrorLine(it.message) }
    }
}

@Composable
private fun TypeChoice(vm: InvestScanViewModel, row: ScanRowUi) {
    val types = listOf(TradeType.BUY to "买入", TradeType.SELL to "卖出", TradeType.DIVIDEND to "分红")
    Choice(
        types.mapIndexed { i, (_, label) -> ScanOption(i.toLong(), label) },
        onPick = { vm.setType(row.id, types[it.toInt()].first) },
    ) { open ->
        val current = types.firstOrNull { it.first == row.draft.type }?.second ?: "请选择"
        Value("$current ▾", Modifier.testTag(INVEST_SCAN_TYPE_TAG).clickable(onClick = open))
    }
}

@Composable
private fun Line(label: String, value: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterEnd) { value() }
    }
}

@Composable
private fun Value(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyLarge.tabular(), textAlign = TextAlign.End)

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "请填") {
    BasicTextField(
        value,
        onChange,
        modifier.width(200.dp),
        singleLine = true,
        textStyle = MaterialTheme.typography.titleLarge.tabular().copy(color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.End),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterEnd) {
                if (value.isEmpty()) {
                    Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                field()
            }
        },
    )
}
