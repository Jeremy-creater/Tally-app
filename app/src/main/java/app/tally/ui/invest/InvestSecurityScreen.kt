package app.tally.ui.invest

import androidx.compose.ui.unit.sp
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Edit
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.PriceChartScale
import app.tally.core.invest.TradeType
import app.tally.ui.manage.ConfirmDeleteDialog
import app.tally.ui.theme.tabular

/**
 * 单个标的页（效果图 ⑨）：持仓汇总（点“现价”填现价，效果图 ⑭）、成本线和填过的现价走势、交易记录（点一笔改删）；
 * 右上角 ✎ 改标的（效果图 ⑮），改标的页在这一页里切换，返回键先关它。每次进来都重读。
 * [onPortfolio] 报告这个标的现在在哪个组合（移走后返回键要回到新组合）；删掉后走 [onBack]。
 */
@Composable
fun InvestSecurityScreen(
    vm: InvestSecurityViewModel,
    securityId: Long,
    onPortfolio: (Long) -> Unit,
    onBack: () -> Unit,
    onEditTrade: (Long) -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    LaunchedEffect(securityId) { vm.refresh(securityId) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 换标的时，上一个标的的内容不显示
    val ui = state.takeIf { it.securityId == securityId } ?: InvestSecurityUi()
    LaunchedEffect(ui.portfolioId) { ui.portfolioId?.let(onPortfolio) }

    BackHandler(enabled = ui.editor != null) { vm.closeEditor() }

    val editor = ui.editor
    if (editor != null) {
        SecurityEditor(ui, editor, vm, onDeleted = onBack)
    } else {
        SecurityPage(ui, vm, securityId, onBack, onEditTrade, bottomBar)
    }
    ui.priceDialog?.let { PriceDialog(ui, it, vm) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecurityPage(
    ui: InvestSecurityUi,
    vm: InvestSecurityViewModel,
    securityId: Long,
    onBack: () -> Unit,
    onEditTrade: (Long) -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val ready = ui.loaded && !ui.failed && !ui.gone
    Scaffold(
        modifier = Modifier.testTag(INVEST_SECURITY_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                title = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(ui.name, Modifier.alignByBaseline())
                        if (ready) {
                            Text(
                                listOf(ui.code, ui.portfolioName).filter { it.isNotEmpty() }.joinToString(" · "),
                                Modifier.alignByBaseline(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (ready) IconButton(onClick = vm::openEditor) { Icon(Icons.Outlined.Edit, contentDescription = "改标的") }
                },
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            when {
                !ui.loaded -> {}
                ui.failed -> item { Notice("读取数据出错，这个标的暂时显示不了", onRetry = { vm.refresh(securityId) }) }
                ui.gone -> item { Notice("这个标的已经不在了") }
                else -> {
                    item { SecurityHeader(ui, onPrice = vm::openPrice) }
                    item { Spacer(Modifier.height(12.dp)) }
                    item { ChartCard(ui.chart) }
                    item { Spacer(Modifier.height(12.dp)) }
                    val trades = ui.trades
                    item {
                        CardRow(first = true, last = false) {
                            Row(Modifier.padding(top = 12.dp)) {
                                Text("交易记录", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    InvestFormat.tradeCount(trades.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (trades.isEmpty()) {
                        item { CardRow(first = false, last = true) { Hint("还没有交易记录") } }
                    } else {
                        items(trades.size, key = { trades[it].tradeId }) { i ->
                            CardRow(first = false, last = i == trades.lastIndex) { SecurityTradeLine(trades[i], onEditTrade) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityHeader(ui: InvestSecurityUi, onPrice: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text("持仓市值（${ui.currency.nameZh}）", style = MaterialTheme.typography.labelMedium)
                    // 右边还有净投入：金额很大时缩小，不折行
                    val big = MaterialTheme.typography.headlineLarge.tabular()
                    BasicText(
                        ui.marketValue,
                        style = big.copy(fontWeight = FontWeight.Bold, color = LocalContentColor.current),
                        maxLines = 1,
                        softWrap = false,
                        autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = big.fontSize, stepSize = 0.5.sp),
                    )
                }
                Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.End) {
                    Text("净投入", style = MaterialTheme.typography.labelSmall)
                    Figure(ui.netInvested)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("持仓数量", Alignment.Start) { Figure(ui.quantity) }
                Metric("摊薄成本", Alignment.CenterHorizontally) { Figure(ui.cost) }
                PriceCell(ui, onPrice)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("浮动盈亏", Alignment.Start) { Signed(ui.pl) }
                Metric("收益率", Alignment.CenterHorizontally) { Signed(ui.returnRate) }
                Metric("已实现", Alignment.End) { Signed(ui.realized) }
            }
        }
    }
}

/** “现价”那一格：整格可点，打开填现价。 */
@Composable
private fun RowScope.PriceCell(ui: InvestSecurityUi, onPrice: () -> Unit) {
    Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = onPrice), horizontalAlignment = Alignment.End) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Outlined.Edit, contentDescription = null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
            Text("现价", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Figure(ui.price)
        if (ui.fromTrade) {
            Text(
                "用成交价",
                Modifier.background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun ChartCard(chart: PriceChartUi?) {
    PageCard {
        Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("成本线 vs 你填过的现价", style = MaterialTheme.typography.titleSmall)
            if (chart == null) {
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Text("还没填过现价", style = MaterialTheme.typography.bodyMedium, color = muted)
                Text("点上面的“现价”填一次，这里就有走势", style = MaterialTheme.typography.bodySmall, color = muted)
            } else {
                PriceChart(chart)
                Row {
                    Text(chart.from, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    Text(chart.to, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private val CHART_HEIGHT = 112.dp
private val CHART_INSET = 6.dp

/** 画走势：core 给的整数坐标（0..10000，y 向上），到这里画图时才换成浮点。 */
@Composable
private fun PriceChart(chart: PriceChartUi) {
    val line = MaterialTheme.colorScheme.primary
    val costColor = Color(0xFFB8891D)
    val max = PriceChartScale.MAX
    Box(Modifier.fillMaxWidth().height(CHART_HEIGHT).semantics { contentDescription = "现价走势图" }) {
        Canvas(Modifier.fillMaxSize()) {
            val inset = CHART_INSET.toPx()
            fun x(v: Int) = inset + (size.width - 2 * inset) * v / max
            fun y(v: Int) = inset + (size.height - 2 * inset) * (max - v) / max
            chart.scale.costY?.let {
                drawLine(
                    costColor,
                    Offset(x(0), y(it)),
                    Offset(x(max), y(it)),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
                )
            }
            val points = chart.scale.points
            val path = Path()
            points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p.x), y(p.y)) else path.lineTo(x(p.x), y(p.y)) }
            drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = points.last()
            drawCircle(line, radius = 4.dp.toPx(), center = Offset(x(last.x), y(last.y)))
        }
        val costY = chart.scale.costY
        if (costY != null && chart.costLabel != null) {
            // 写在成本线上面；线贴着顶时放到线下面
            val at = CHART_INSET + (CHART_HEIGHT - CHART_INSET * 2) * (max - costY).toFloat() / max.toFloat()
            Text(
                chart.costLabel,
                Modifier.align(Alignment.TopEnd).offset(y = if (at >= 18.dp) at - 18.dp else at + 2.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SecurityTradeLine(t: SecurityTradeUi, onEdit: (Long) -> Unit) {
    TradeRecordRow(
        type = t.type,
        title = t.title,
        amount = t.amount.text,
        amountColor = toneColor(t.amount.tone),
        detail = t.detail,
        time = t.time,
        onClick = { onEdit(t.tradeId) },
    )
}

/**
 * 填现价（效果图 ⑭）：上面是对话框卡片，下面是数字键盘；两个“保存”做同一件事。
 */
@Composable
private fun PriceDialog(ui: InvestSecurityUi, dialog: PriceDialogUi, vm: InvestSecurityViewModel) {
    Dialog(onDismissRequest = vm::closePrice, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // 键盘贴着屏幕底，卡片在上面剩下的地方居中（屏幕矮或字大时卡片可以滚）
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                Surface(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val muted = MaterialTheme.colorScheme.onSurfaceVariant
                        Text("填${ui.name}的现价（${ui.currency.nameZh}）", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (dialog.text.isEmpty()) "0" else grouped(dialog.text),
                            style = MaterialTheme.typography.headlineMedium.tabular(),
                            color = if (dialog.text.isEmpty()) muted else MaterialTheme.colorScheme.onSurface,
                        )
                        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.primary)
                        ui.lastEntered?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                        Text("保存后记下现在的时间，以前填过的都留着，用来画走势线", style = MaterialTheme.typography.bodySmall, color = muted)
                        dialog.error?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = vm::closePrice) { Text("取消") }
                            TextButton(onClick = vm::savePrice, enabled = !dialog.saving) { Text("保存") }
                        }
                    }
                }
            }
            TradeKeypad(onKey = vm::priceKey, onNext = null, onSave = vm::savePrice, saveEnabled = !dialog.saving)
        }
    }
}

/** 改标的（效果图 ⑮）：名称、代码、市场、所属组合；最下面“删除这个标的”。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SecurityEditor(ui: InvestSecurityUi, e: SecurityEditorUi, vm: InvestSecurityViewModel, onDeleted: () -> Unit) {
    Scaffold(
        modifier = Modifier.testTag(INVEST_SECURITY_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = vm::closeEditor) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = { Text("改标的") },
                actions = { TextButton(onClick = vm::saveEditor, enabled = !e.saving) { Text("保存") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PageCard {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(e.name, vm::editName, Modifier.fillMaxWidth(), label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(e.code, vm::editCode, Modifier.fillMaxWidth(), label = { Text("代码（可不填）") }, singleLine = true)
                    Choice(
                        "市场",
                        ui.markets.firstOrNull { it.id == e.marketId }?.name ?: "不选",
                        listOf<Pair<Long?, String>>(null to "不选") + ui.markets.map { it.id to it.name },
                        vm::editMarket,
                    )
                    HorizontalDivider()
                    Choice(
                        "所属组合",
                        ui.portfolios.firstOrNull { it.id == e.portfolioId }?.name.orEmpty(),
                        ui.portfolios.map { it.id to it.name },
                        vm::editPortfolio,
                    )
                }
            }
            e.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            PageCard {
                Text(
                    "删除这个标的",
                    Modifier.fillMaxWidth().clickable(onClick = vm::requestDelete).padding(vertical = 16.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
    e.deleteCounts?.let {
        ConfirmDeleteDialog(
            title = "删除${ui.name}?",
            body = "将同时删除 ${it.trades} 笔交易和 ${it.prices} 条现价，删了不能恢复。其他标的不受影响。",
            onConfirm = { vm.confirmDelete(onDeleted) },
            onDismiss = vm::cancelDelete,
        )
    }
}

/** 一行“标签 … 当前值 ›”，点开下拉里选。 */
@Composable
private fun <T> Choice(label: String, value: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$value ›", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((key, name) in options) {
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = { open = false; onPick(key) },
                    modifier = Modifier.testTag(INVEST_PORTFOLIO_OPTION_TAG),
                )
            }
        }
    }
}
