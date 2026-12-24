package app.tally.ui.invest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.BaseSwitchPreview
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.ledger.LedgerPalette
import app.tally.data.invest.InvestMarketEntity
import app.tally.ui.manage.ConfirmDeleteDialog
import app.tally.ui.manage.NameEditor
import java.time.LocalTime
import java.util.Locale
import kotlin.math.roundToInt

/** 投资账本设置页里的组合编辑页（新建 / 修改）。 */
const val INVEST_PORTFOLIO_EDITOR_TAG = "investPortfolioEditor"

/** 投资账本设置页里的市场管理页。 */
const val INVEST_MARKETS_TAG = "investMarkets"

/**
 * 投资账本的设置页（效果图 ⑫）：组合（拖动或无障碍“上移/下移”调顺序，点开修改）、市场、参考汇率、本位币（只读），
 * “备份与恢复”进整机备份页，“导出 CSV”进导出页（[onExport]），最下面是清空区（[wipe]，F13-11）。
 * 组合编辑页（效果图 ⑬）和市场管理页在这一页里切换，返回键先关它们。
 */
@Composable
fun InvestSettingsScreen(
    vm: InvestSettingsViewModel,
    bottomBar: @Composable () -> Unit,
    onBackup: () -> Unit,
    onExport: () -> Unit,
    lock: @Composable () -> Unit,
    wipe: @Composable () -> Unit,
) {
    val rows by vm.portfolios.collectAsStateWithLifecycle()
    val markets by vm.markets.collectAsStateWithLifecycle()
    val base by vm.base.collectAsStateWithLifecycle()
    val rates by vm.rates.collectAsStateWithLifecycle()
    val editor by vm.editor.collectAsStateWithLifecycle()
    val rate by vm.rate.collectAsStateWithLifecycle()
    var marketsOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(marketsOpen) { vm.clearMessage() }

    BackHandler(enabled = editor != null || marketsOpen || rate != null) {
        when {
            editor != null -> vm.closeEditor()
            marketsOpen -> marketsOpen = false
            else -> vm.closeRate()
        }
    }

    val e = editor
    when {
        e != null -> PortfolioEditor(e, rows, vm)
        marketsOpen -> MarketsPage(markets, vm, onBack = { marketsOpen = false })
        else -> SettingsList(
            rows, markets, base, rates, rate, vm,
            onMarkets = { marketsOpen = true },
            onBackup = onBackup,
            onExport = onExport,
            wipe = wipe,
            lock = lock,
            bottomBar = bottomBar,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsList(
    rows: List<PortfolioRowUi>,
    markets: List<InvestMarketEntity>,
    base: InvestCurrency?,
    rates: List<RateRowUi>,
    rate: RateEditorUi?,
    vm: InvestSettingsViewModel,
    onMarkets: () -> Unit,
    onBackup: () -> Unit,
    onExport: () -> Unit,
    wipe: @Composable () -> Unit,
    lock: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val message by vm.message.collectAsStateWithLifecycle()
    Scaffold(
        modifier = Modifier.testTag(INVEST_SETTINGS_TAG),
        topBar = { TopAppBar(title = { Text("设置") }) },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Section("组合（拖动调顺序）") {
                for ((i, row) in rows.withIndex()) {
                    PortfolioRow(row, i, rows.size, onClick = { vm.editPortfolio(row) }, onMoveBy = { vm.moveBy(row.id, it) })
                }
                SettingRow(onClick = vm::newPortfolio) {
                    Text("＋ 新建组合", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
                }
            }
            Section("市场（给标的分类用，可不填）") {
                SettingRow(onClick = onMarkets) {
                    Text(
                        if (markets.isEmpty()) "还没有市场" else markets.joinToString(" · ") { it.name },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text("管理 ›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (base != null) {
                Section("参考汇率（只用来折合总资产，不改任何已记的金额）") {
                    for (r in rates) {
                        if (rate?.currency == r.currency) {
                            RateEditor(rate, base, vm)
                            continue
                        }
                        SettingRow(onClick = { vm.openRate(r.currency) }) {
                            Text("1 ${r.currency.code} =", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            if (r.rateE6 == null) {
                                Text("未填", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text("${rateText(r.rateE6)} ${base.code}", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Section("本账本") {
                    SettingRow(onClick = vm::openBaseChooser) {
                        Column(Modifier.weight(1f)) {
                            Text("记账本位币", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "总资产、盈亏折合成这个币种",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(currencyLabel(base), fontWeight = FontWeight.SemiBold)
                        Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "点“记账本位币”进入切换页；只能选人民币或美元",
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Section("数据") {
                SettingRow(onClick = onBackup) {
                    Text("备份与恢复", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SettingRow(onClick = onExport) {
                    Text("导出 CSV", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            lock()
            wipe()
            Spacer(Modifier.height(4.dp))
        }
    }
    val switch by vm.baseSwitch.collectAsStateWithLifecycle()
    if (switch.chooserOpen) BaseChooserDialog(base, onChoose = vm::chooseBase, onDismiss = vm::closeBaseChooser)
    switch.preview?.let { BaseSwitchDialog(it, switch.working, onConfirm = vm::confirmBaseSwitch, onDismiss = vm::cancelBaseSwitch) }
}

/** 选新本位币的小框：只给人民币和美元。 */
@Composable
private fun BaseChooserDialog(base: InvestCurrency?, onChoose: (InvestCurrency) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记账本位币") },
        text = {
            Column {
                for (c in listOf(InvestCurrency.CNY, InvestCurrency.USD)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onChoose(c) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(currencyLabel(c), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        if (c == base) Text("现在用的", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 换本位币的确认框（效果图 ②）：每个币种“现在 → 换完”，被清空的要标出来，总资产前后，最后是取整误差的提醒。 */
@Composable
private fun BaseSwitchDialog(p: BaseSwitchPreview, working: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val oldBase = p.oldBase
    val newBase = p.newBase
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("把本位币从${oldBase.nameZh}换成${newBase.nameZh}？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "只换“折合总资产用的币种”。你记过的交易、兑换、现价、组合币种都不动。参考汇率按下面这样重算：",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Column {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("币种", Modifier.weight(0.8f), style = MaterialTheme.typography.labelMedium)
                        Text("现在", Modifier.weight(1.4f), style = MaterialTheme.typography.labelMedium)
                        Text("换完", Modifier.weight(1.4f), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End)
                    }
                    for (r in p.rows) {
                        HorizontalDivider()
                        val rb = r.before
                        val ra = r.after
                        val now = when {
                            r.currency == oldBase -> "（本位币）"
                            rb != null -> "1 ${r.currency.code} = ${rateText(rb)} ${oldBase.code}"
                            else -> "未填"
                        }
                        val after = when {
                            r.currency == newBase -> "（新本位币）"
                            ra != null -> "1 ${r.currency.code} = ${rateText(ra)} ${newBase.code}"
                            rb != null -> "会被清空（要重新填）"
                            else -> "仍未填（要你填）"
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {},
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(r.currency.nameZh, Modifier.weight(0.8f), style = MaterialTheme.typography.bodyMedium)
                            Text(now, Modifier.weight(1.4f), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                after,
                                Modifier.weight(1.4f),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.End,
                                color = if (r.currency != newBase && r.after == null) MaterialTheme.colorScheme.error else Color.Unspecified,
                            )
                        }
                    }
                }
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "总资产：${InvestFormat.plain(p.beforeTotalMinor, oldBase)} → 约 ${InvestFormat.plain(p.afterTotalMinor, newBase)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val missing = (p.missingBefore + p.missingAfter).distinct().sortedBy { it.ordinal }
                        if (missing.isNotEmpty()) {
                            Text(
                                "没填汇率、没算进总额的：${missing.joinToString("、") { it.nameZh }}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text(roundTripText(p), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = !working) { Text("换成${newBase.nameZh}") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text("取消") } },
    )
}

/** 取整提醒：再换回原来的本位币，新本位币对旧本位币的汇率会变成多少（第 6 位小数取整）。 */
private fun roundTripText(p: BaseSwitchPreview): String {
    val oldAfter = p.rows.firstOrNull { it.currency == p.oldBase }?.after
    val head = "再换回${p.oldBase.nameZh}，汇率会差第 6 位小数的取整"
    if (oldAfter == null) return "$head；这次换完要重新填的汇率，换回去也要重新填。"
    val back = java.math.BigDecimal(1_000_000_000_000L).divide(java.math.BigDecimal(oldAfter), 0, java.math.RoundingMode.HALF_UP).toLong()
    return "$head（1 ${p.newBase.nameZh} = ${rateText(back)} ${p.oldBase.nameZh}），到时可以在设置里重新填准确的汇率。"
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
private fun SettingRow(onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * 一个组合行：颜色点、名字、币种标、“目标 35% · 3 个标的”，右边是拖动把手。
 * 拖动松手时按挪过的行数换位置；无障碍里有“上移”“下移”。
 */
@Composable
private fun PortfolioRow(row: PortfolioRowUi, index: Int, count: Int, onClick: () -> Unit, onMoveBy: (Int) -> Unit) {
    var offset by remember(row.id) { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(0) }
    val actions = buildList {
        if (index > 0) add(CustomAccessibilityAction("上移") { onMoveBy(-1); true })
        if (index < count - 1) add(CustomAccessibilityAction("下移") { onMoveBy(1); true })
    }
    Row(
        Modifier.fillMaxWidth()
            .zIndex(if (offset != 0f) 1f else 0f)
            .graphicsLayer { translationY = offset }
            .onSizeChanged { height = it.height }
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .semantics { customActions = actions }
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(10.dp).background(
                row.colorKey?.let { LedgerPalette.byKey(it).light.primary.toColor() } ?: MaterialTheme.colorScheme.outlineVariant,
                CircleShape,
            ),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(row.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    row.currency.code,
                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Text(
                "${row.targetBp?.let { "目标 ${it / 100}%" } ?: "没设目标"} · ${row.securityCount} 个标的",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Filled.DragHandle,
            contentDescription = null,
            modifier = Modifier.padding(start = 8.dp).size(24.dp).pointerInput(row.id) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        val steps = if (height > 0) (offset / height).roundToInt() else 0
                        offset = 0f
                        if (steps != 0) onMoveBy(steps)
                    },
                    onDragCancel = { offset = 0f },
                ) { change, dy ->
                    change.consume()
                    offset += dy
                }
            },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun Long.toColor(): Color = Color(this.toInt())

/** 新建 / 修改组合（效果图 ⑬）：名字、币种、目标占比、颜色；修改时最下面是“删除这个组合”。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PortfolioEditor(e: PortfolioEditorUi, rows: List<PortfolioRowUi>, vm: InvestSettingsViewModel) {
    Scaffold(
        modifier = Modifier.testTag(INVEST_PORTFOLIO_EDITOR_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = vm::closeEditor) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = { Text(if (e.id == null) "新建组合" else "修改组合") },
                actions = { TextButton(onClick = vm::saveEditor, enabled = !e.saving) { Text("保存") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = e.name,
                        onValueChange = vm::editName,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("名字") },
                        singleLine = true,
                    )
                    Text("币种", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in InvestCurrency.entries) {
                            FilterChip(selected = c == e.currency, onClick = { vm.editCurrency(c) }, label = { Text(currencyLabel(c)) })
                        }
                    }
                    OutlinedTextField(
                        value = e.target,
                        onValueChange = vm::editTarget,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("目标占比") },
                        suffix = { Text("%") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }
            targetsOverHint(e.id, e.target, rows)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
            }
            e.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            ScanDefaultsCard(e, vm)
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("颜色", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (color in LedgerPalette.colors) {
                            val selected = color.key == e.colorKey
                            Box(
                                Modifier.size(32.dp)
                                    .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                    .padding(if (selected) 5.dp else 0.dp)
                                    .background(color.light.primary.toColor(), CircleShape)
                                    .clickable { vm.editColor(if (selected) null else color.key) }
                                    .semantics { contentDescription = "颜色 ${color.key}" },
                            )
                        }
                    }
                }
            }
            if (e.id != null) {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Text(
                        "删除这个组合",
                        Modifier.fillMaxWidth().clickable(onClick = vm::requestDelete).padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
    if (e.confirmDelete) {
        ConfirmDeleteDialog(
            title = "删除组合「${e.name}」？",
            body = "这个组合是空的，删了就没有了。",
            onConfirm = vm::confirmDelete,
            onDismiss = vm::cancelDelete,
        )
    }
}

/** 组合的图片识别默认值（F20-23）：默认手续费、默认时间，两项都可以不填。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScanDefaultsCard(e: PortfolioEditorUi, vm: InvestSettingsViewModel) {
    var pickTime by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("图片识别默认值", style = MaterialTheme.typography.titleSmall)
            Text(
                "从截图识别记账时，只在图上没写时用。可以不填。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = e.fee,
                onValueChange = vm::editFee,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("默认手续费") },
                suffix = { Text(e.currency.code) },
                supportingText = if (e.fee.isBlank()) ({ Text("未填") }) else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable { pickTime = true }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("默认时间", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        e.time?.let { "%02d:%02d".format(Locale.ROOT, it.hour, it.minute) } ?: "未填",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (e.time != null) TextButton(onClick = { vm.editTime(null) }) { Text("清除") }
            }
        }
    }
    if (pickTime) {
        val start = e.time ?: LocalTime.NOON
        val picker = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            text = { TimePicker(picker) },
            confirmButton = {
                TextButton(onClick = { vm.editTime(LocalTime.of(picker.hour, picker.minute)); pickTime = false }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("取消") } },
        )
    }
}

/**
 * 从组合页右上角 ✎ 进来的组合编辑页（D22，同一个 [PortfolioEditor]）：保存、返回或删掉以后调 [onClose]，
 * [onClose] 的参数为真表示这个组合已经删掉了。[session] 每次点 ✎ 换一个。
 */
@Composable
fun InvestPortfolioEditPage(vm: InvestSettingsViewModel, portfolioId: Long, session: Int, onClose: (deleted: Boolean) -> Unit) {
    val rows by vm.portfolios.collectAsStateWithLifecycle()
    val editor by vm.editor.collectAsStateWithLifecycle()
    val left by vm.left.collectAsStateWithLifecycle()
    LaunchedEffect(session) { vm.openPortfolio(portfolioId, session) }
    // 只认这一次打开的结果
    left?.takeIf { it.session == session }?.let { result -> LaunchedEffect(result) { onClose(result.deleted) } }
    BackHandler { vm.closeEditor() }
    val message by vm.message.collectAsStateWithLifecycle()
    val open = editor
    if (open != null) {
        PortfolioEditor(open, rows, vm)
    } else {
        // 读默认值失败时编辑页打不开：说明原因、给返回，不留空白页
        message?.let { OpenFailed(it, onBack = vm::closeEditor) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenFailed(message: String, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                title = { Text("修改组合") },
            )
        },
    ) { padding ->
        Text(message, Modifier.padding(padding).padding(16.dp), color = MaterialTheme.colorScheme.error)
    }
}

/** 市场管理：新建、改名、删除（删了只是标的不再标这个市场，标的都还在）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MarketsPage(markets: List<InvestMarketEntity>, vm: InvestSettingsViewModel, onBack: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<InvestMarketEntity?>(null) }
    var deleting by remember { mutableStateOf<InvestMarketEntity?>(null) }
    val message by vm.message.collectAsStateWithLifecycle()
    // 改名中的市场被删掉了，改名卡片跟着关（留着点“确定”会去改一个不存在的市场）
    LaunchedEffect(markets) {
        if (renaming?.let { r -> markets.none { it.id == r.id } } == true) renaming = null
    }
    Scaffold(
        modifier = Modifier.testTag(INVEST_MARKETS_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                title = { Text("市场") },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            message?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error) }
            renaming?.let { m ->
                NameEditor("改市场名", m.name, onConfirm = { name, done -> vm.renameMarket(m.id, name, done) }, onDismiss = { renaming = null })
            }
            if (adding) {
                NameEditor("新建市场", "", onConfirm = { name, done -> vm.addMarket(name, done) }, onDismiss = { adding = false })
            }
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    for ((i, m) in markets.withIndex()) {
                        if (i > 0) HorizontalDivider()
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(m.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            IconButton(onClick = { renaming = m }) { Icon(Icons.Outlined.Edit, contentDescription = "改名 ${m.name}") }
                            IconButton(onClick = { deleting = m }) { Icon(Icons.Outlined.Delete, contentDescription = "删除 ${m.name}") }
                        }
                    }
                    SettingRow(onClick = { adding = true }) {
                        Text("＋ 新建市场", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
    deleting?.let { m ->
        ConfirmDeleteDialog(
            title = "删除市场「${m.name}」？",
            body = "用这个市场的标的都还在，只是不再标这个市场。",
            onConfirm = { vm.deleteMarket(m.id) },
            onDismiss = { deleting = null },
        )
    }
}

/**
 * 填参考汇率（就地展开在这一行，不另开窗口）：“1 USD = ? CNY”。按收支账本汇率页同样的规则检查
 * （最多 6 位小数，大于 0、不超过 1000），提示也一样。
 */
@Composable
private fun RateEditor(e: RateEditorUi, base: InvestCurrency, vm: InvestSettingsViewModel) {
    // 从总览点“去填”进来时，这一行可能在屏幕下面：打开就滚到看得见
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(e.currency) { view.bringIntoView() }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(view).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = e.text,
            onValueChange = vm::editRate,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("1 ${e.currency.code} = ? ${base.code}") },
            singleLine = true,
            isError = e.error != null,
            supportingText = e.error?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (e.canClear) TextButton(onClick = vm::clearRate, enabled = !e.saving) { Text("清除") }
            TextButton(onClick = vm::closeRate) { Text("取消") }
            TextButton(onClick = vm::saveRate, enabled = !e.saving) { Text("保存") }
        }
    }
}
