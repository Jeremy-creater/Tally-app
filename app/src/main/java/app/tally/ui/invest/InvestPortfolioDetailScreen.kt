package app.tally.ui.invest

import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.HoldingSort
import app.tally.core.invest.HoldingSortKey
import app.tally.core.invest.HoldingSortState
import app.tally.core.invest.SortDirection
import app.tally.core.invest.Tone
import app.tally.core.invest.TradeType
import app.tally.ui.theme.tabular

/** 持仓表头（排序）的标记：每一列一个。 */
fun holdingHeaderTag(key: HoldingSortKey): String = "investHoldingHeader_${key.name}"

/** 组合详情的三栏。 */
enum class DetailTab(val label: String) { HOLDINGS("持仓"), TRADES("交易记录"), CLOSED("已清仓") }

/**
 * 组合详情（PRD F12-8/F12-11，效果图 ⑤ ⑪）：汇总卡；持仓（最下面是“还没有交易”）、交易记录、已清仓三栏。
 * 点交易进记一笔页改删（[onEditTrade]），点标的进标的页（[onOpenSecurity]）。每次进来都重读。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestPortfolioDetailScreen(
    vm: InvestPortfolioViewModel,
    portfolioId: Long,
    tab: DetailTab,
    onTab: (DetailTab) -> Unit,
    onBack: () -> Unit,
    onEditTrade: (Long) -> Unit,
    onOpenSecurity: (Long) -> Unit,
    onEdit: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    LaunchedEffect(portfolioId) { vm.refresh(portfolioId) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 换组合时，上一个组合的内容不显示
    val ui = state.takeIf { it.portfolioId == portfolioId } ?: InvestPortfolioUi()
    // 表头排序只在这个页面里记着，离开就恢复录入顺序（PRD F15-4）
    var sort by remember(portfolioId) { mutableStateOf<HoldingSortState?>(null) }
    Scaffold(
        modifier = Modifier.testTag(INVEST_PORTFOLIO_DETAIL_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(ui.name)
                        if (ui.name.isNotEmpty()) {
                            Text(
                                ui.currency.code,
                                Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                },
                actions = {
                    if (ui.loaded && !ui.failed && !ui.gone) {
                        IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, contentDescription = "编辑组合") }
                    }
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
                ui.failed -> item { Notice("读取数据出错，这个组合暂时显示不了", onRetry = { vm.refresh(portfolioId) }) }
                ui.gone -> item { Notice("这个组合已经不在了") }
                else -> {
                    item { Header(ui) }
                    item { Tabs(tab, onTab) }
                    when (tab) {
                        DetailTab.HOLDINGS -> holdings(ui, sort, { sort = HoldingSort.next(sort, it) }, onOpenSecurity)
                        DetailTab.TRADES -> trades(ui.trades, onEditTrade)
                        DetailTab.CLOSED -> closed(ui.closed, onOpenSecurity)
                    }
                }
            }
        }
    }
}

/** 持仓和已清仓的行数就是标的数（很少），整栏一起画；只有交易记录会很长，才逐行懒加载。 */
private fun LazyListScope.holdings(
    ui: InvestPortfolioUi,
    sort: HoldingSortState?,
    onSort: (HoldingSortKey) -> Unit,
    onOpen: (Long) -> Unit,
) {
    item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.holdings.isEmpty()) {
                Hint("现在没有持仓。点下面的 ＋ 记一笔。")
            } else {
                // 表格四列要在一屏里排下：系统字体放得再大，这张表的字最多放大到 1.15 倍，名称才不会被挤成“亚…”。
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, HOLDING_MAX_FONT_SCALE))) {
                    PageCard {
                        BoxWithConstraints {
                            val columns = holdingColumns(ui.holdings, maxWidth)
                            CompositionLocalProvider(LocalHoldingColumns provides columns) {
                                Column {
                                    HoldingHeader(sort, onSort)
                                    for (h in HoldingSort.sort(ui.holdings, sort) { it, key -> it.sortValue(key) }) HoldingLine(h, onOpen)
                                }
                            }
                        }
                    }
                }
            }
            if (ui.noTrade.isNotEmpty()) {
                PageCard {
                    Text("还没有交易", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelMedium)
                    for (s in ui.noTrade) {
                        SecurityLine(s.name, s.code, onClick = { onOpen(s.securityId) }) {
                            Text(
                                "建了标的，还没买",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.trades(trades: List<TradeRowUi>, onEdit: (Long) -> Unit) {
    if (trades.isEmpty()) {
        item { EmptyCard("还没有交易记录") }
    } else {
        items(trades.size, key = { trades[it].tradeId }) { i ->
            CardRow(first = i == 0, last = i == trades.lastIndex) { TradeLine(trades[i], onEdit) }
        }
    }
}

private fun LazyListScope.closed(closed: List<ClosedUi>, onOpen: (Long) -> Unit) {
    item {
        if (closed.isEmpty()) {
            EmptyCard("还没有清仓的标的")
        } else {
            PageCard {
                for (c in closed) ClosedLine(c, onOpen)
            }
        }
    }
}

@Composable
private fun ClosedLine(c: ClosedUi, onOpen: (Long) -> Unit) {
    SecurityLine(
        c.name,
        c.code,
        onClick = { onOpen(c.securityId) },
        end = {
            Column(horizontalAlignment = Alignment.End) {
                Text("已实现", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Signed(c.realized)
            }
        },
    ) {
        Text(c.lastSell, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PageCard(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(horizontal = 16.dp)) { content() }
    }
}

/** 交易记录卡里的一行：[first] 带上圆角，[last] 带下圆角。 */
@Composable
internal fun CardRow(first: Boolean, last: Boolean, content: @Composable () -> Unit) {
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 16.dp),
    ) { content() }
}

@Composable
internal fun Notice(text: String, onRetry: (() -> Unit)? = null) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            onRetry?.let { Button(onClick = it) { Text("重试") } }
        }
    }
}

/** 一栏里什么都没有时：一张卡片，提示居中（F19-4）。 */
@Composable
private fun EmptyCard(text: String) {
    Box(Modifier.testTag(EMPTY_CARD_TAG)) {
        PageCard {
            Text(
                text,
                Modifier.fillMaxWidth().padding(vertical = 24.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(16.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Header(ui: InvestPortfolioUi) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text("市值（${ui.currency.nameZh}）", style = MaterialTheme.typography.labelMedium)
                Text(ui.marketValue, style = MaterialTheme.typography.headlineLarge.tabular(), fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("浮动盈亏", Alignment.Start) { Signed(ui.pl) }
                Metric("收益率", Alignment.CenterHorizontally) { Signed(ui.returnRate) }
                Metric("净投入", Alignment.End) { Figure(ui.netInvested) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("已实现盈亏", Alignment.Start) { Signed(ui.realized) }
                Metric("占总资产", Alignment.CenterHorizontally) { Figure(ui.share) }
                Metric("目标", Alignment.End) { Figure(ui.target) }
            }
        }
    }
}

@Composable
internal fun RowScope.Metric(label: String, align: Alignment.Horizontal, value: @Composable () -> Unit) {
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = align) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        value()
    }
}

@Composable
internal fun Figure(text: String) = MetricValue(text, Color.Unspecified)

/** 顶部卡片里三列并排的数：放不下就缩小，不折行。 */
@Composable
private fun MetricValue(text: String, color: Color, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleSmall.tabular()
    BasicText(
        text,
        modifier,
        style = style.copy(fontWeight = FontWeight.Bold, color = color.takeOrElse { LocalContentColor.current }),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

/** 涨红跌绿，没变化不上色。 */
@Composable
internal fun Signed(value: SignedText) {
    MetricValue(value.text, toneColor(value.tone), Modifier.semantics { this[InvestTone] = value.tone })
}

@Composable
internal fun toneColor(tone: Tone): Color = when (tone) {
    Tone.UP -> upColor()
    Tone.DOWN -> downColor()
    Tone.FLAT -> Color.Unspecified
}

@Composable
internal fun upColor(): Color = if (isSystemInDarkTheme()) Color(0xFFFF8A80) else Color(0xFFC64C44)

@Composable
internal fun downColor(): Color = if (isSystemInDarkTheme()) Color(0xFF6FCF97) else Color(0xFF5A9438)

@Composable
private fun Tabs(current: DetailTab, onPick: (DetailTab) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        for (tab in DetailTab.entries) {
            val selected = tab == current
            Column(
                Modifier.weight(1f).heightIn(min = 48.dp).selectable(selected = selected, role = Role.Tab, onClick = { onPick(tab) }),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    tab.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(40.dp).height(3.dp).background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent))
            }
        }
    }
}

/** 标的的一行：左边名称前两个字的方块，中间名称、代码和 [sub]，右边 [end]。整行可点。 */
@Composable
private fun SecurityLine(
    name: String,
    code: String,
    onClick: () -> Unit,
    end: @Composable () -> Unit = {},
    sub: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = RECORD_ROW_MIN_HEIGHT).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(32.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) {
            Text(name.take(name.offsetByCodePoints(0, minOf(2, name.codePointCount(0, name.length)))), style = MaterialTheme.typography.labelSmall)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                if (code.isNotEmpty()) {
                    Text(code, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            sub()
        }
        end()
    }
}

private const val HOLDING_MAX_FONT_SCALE = 1.15f
private val COL_GAP = 8.dp
private const val CELL_SP = 14f

/** 持仓表后三列的宽度和整张表字号的缩放比例（F18-4）。第一列用剩下的宽度。 */
internal data class HoldingColumns(val pl: Dp, val qty: Dp, val price: Dp, val scale: Float)

private val LocalHoldingColumns = staticCompositionLocalOf { HoldingColumns(82.dp, 80.dp, 66.dp, 1f) }

/** 按这张表里最宽的内容定列宽；总宽放不下时，列宽和字号按同一比例缩小，每个数字都只占一行。 */
@Composable
private fun holdingColumns(holdings: List<HoldingUi>, available: Dp): HoldingColumns {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val cell = MaterialTheme.typography.bodyMedium.copy(fontSize = CELL_SP.sp).tabular()
    val bold = cell.copy(fontWeight = FontWeight.SemiBold)
    val head = MaterialTheme.typography.labelSmall
    fun width(text: String, style: TextStyle): Dp = with(density) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp() }
    fun widest(header: String, texts: List<Pair<String, TextStyle>>): Dp =
        texts.fold(width("$header ▲▼", head)) { w, (t, s) -> maxOf(w, width(t, s)) }
    val value = widest("名称/市值", holdings.map { it.marketValue to cell })
    val pl = widest("盈亏比", holdings.flatMap { listOf(it.pl.text to bold, it.returnRate.text to cell) })
    val qty = widest("持仓/占比", holdings.flatMap { listOf(it.quantity to bold, it.share to cell) })
    val price = widest("成本/现价", holdings.flatMap { listOf(it.costPrice to bold, it.price to cell) })
    // 每列多留 1dp，免得取整后差一个像素
    val spare = 1.dp
    val needed = value + pl + qty + price + spare * 4
    val scale = ((available - COL_GAP * 3) / needed).coerceAtMost(1f)
    return HoldingColumns((pl + spare) * scale, (qty + spare) * scale, (price + spare) * scale, scale)
}

/** 持仓表的字：两行一样大（14sp），第一行加粗。 */
@Composable
private fun cellStyle() = MaterialTheme.typography.bodyMedium.copy(fontSize = (CELL_SP * LocalHoldingColumns.current.scale).sp).tabular()

/** 表头：四列，每列带 ▲▼；当前排序的那列变红、只留一个箭头（F15-4）。 */
@Composable
private fun HoldingHeader(sort: HoldingSortState?, onSort: (HoldingSortKey) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(COL_GAP)) {
        HeaderCell(HoldingSortKey.MARKET_VALUE, "名称/市值", sort, onSort, Modifier.weight(1f), Alignment.Start)
        HeaderCell(HoldingSortKey.RETURN_RATE, "盈亏比", sort, onSort, Modifier.width(LocalHoldingColumns.current.pl), Alignment.End)
        HeaderCell(HoldingSortKey.QUANTITY, "持仓/占比", sort, onSort, Modifier.width(LocalHoldingColumns.current.qty), Alignment.End)
        HeaderCell(HoldingSortKey.COST_PRICE, "成本/现价", sort, onSort, Modifier.width(LocalHoldingColumns.current.price), Alignment.End)
    }
}

@Composable
private fun HeaderCell(
    key: HoldingSortKey,
    label: String,
    sort: HoldingSortState?,
    onSort: (HoldingSortKey) -> Unit,
    modifier: Modifier,
    align: Alignment.Horizontal,
) {
    val active = sort?.key == key
    val arrow = when {
        !active -> "▲▼"
        sort?.direction == SortDirection.DESC -> "▼"
        else -> "▲"
    }
    val color = if (active) upColor() else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.heightIn(min = 48.dp).testTag(holdingHeaderTag(key)).clickable(role = Role.Button) { onSort(key) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (align == Alignment.Start) Arrangement.Start else Arrangement.End,
    ) {
        val head = MaterialTheme.typography.labelSmall
        Text(label, style = head.copy(fontSize = head.fontSize * LocalHoldingColumns.current.scale), color = color, maxLines = 1)
        Text(arrow, Modifier.padding(start = 2.dp), style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp), color = color)
    }
}

/** 一只持仓两行：名称（加灰色代码）/市值、盈亏/收益率、数量/占比、成本/现价（F15-2）。整行可点。 */
@Composable
private fun HoldingLine(h: HoldingUi, onOpen: (Long) -> Unit) {
    val style = cellStyle()
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(h.securityId) }.heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(COL_GAP),
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                // 名称先量、先占位；灰色代码只用剩下的地方，放不下就收起，不挤掉名称（F15-2）。
                Text(h.name, style = style, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (h.code.isNotEmpty()) {
                    Text(h.code, Modifier.padding(start = 3.dp), style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = grey, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                }
            }
            Text(h.marketValue, style = style, maxLines = 1, softWrap = false)
        }
        Column(Modifier.width(LocalHoldingColumns.current.pl), horizontalAlignment = Alignment.End) {
            ToneText(h.pl.text, h.pl.tone, style, FontWeight.SemiBold)
            ToneText(h.returnRate.text, h.returnRate.tone, style, null)
        }
        Column(Modifier.width(LocalHoldingColumns.current.qty), horizontalAlignment = Alignment.End) {
            Text(h.quantity, style = style, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            Text(h.share, style = style, color = grey, maxLines = 1, softWrap = false)
        }
        Column(Modifier.width(LocalHoldingColumns.current.price), horizontalAlignment = Alignment.End) {
            Text(h.costPrice, style = style, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            if (h.fromTrade) {
                Text(
                    "用成交价",
                    Modifier.background(Color(0xFFFFF1D6), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = (9f * LocalHoldingColumns.current.scale).sp),
                    color = Color(0xFF8A5A00),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            ToneText(h.price, h.priceTone, style, null)
        }
    }
}

/** 带涨跌色的一格；颜色同时写进语义里，方便测试读。 */
@Composable
private fun ToneText(text: String, tone: Tone, style: TextStyle, weight: FontWeight?) {
    Text(text, Modifier.semantics { this[InvestTone] = tone }, style = style, fontWeight = weight, color = toneColor(tone), maxLines = 1, softWrap = false)
}

@Composable
internal fun TradeLine(t: TradeRowUi, onEdit: (Long) -> Unit) {
    TradeRecordRow(
        type = t.type,
        title = t.title,
        amount = t.amount,
        amountColor = when (t.type) {
            TradeType.BUY, TradeType.OPENING -> upColor()
            TradeType.SELL -> downColor()
            TradeType.DIVIDEND -> Color.Unspecified
            TradeType.CASH_DIVIDEND -> upColor()
        },
        detail = t.detail,
        time = t.time,
        onClick = { onEdit(t.tradeId) },
    )
}

/** 期初行的灰色圆章底色（效果图 ⑥：不用买卖的红绿）。 */
internal val OPENING_BADGE_COLOR = Color(0xFF5B6472)

/** 空列表卡片的测试标记（F19-4）。 */
internal const val EMPTY_CARD_TAG = "invest-empty-card"
