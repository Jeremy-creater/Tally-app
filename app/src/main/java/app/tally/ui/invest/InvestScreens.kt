package app.tally.ui.invest

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.backup.BackupAge
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.Tone
import app.tally.core.ledger.LedgerPalette
import app.tally.ui.backup.BackupReminderCard
import app.tally.ui.components.DonutChart
import app.tally.ui.theme.tabular

/** 这段文字表示的涨跌（界面按它上色，测试也按它看）。 */
val InvestTone = SemanticsPropertyKey<Tone>("InvestTone")

/**
 * 总览页（PRD F12-7，效果图 ④ ⑯）：首页卡、资产分布圆环、我的组合、各币种合计；涨红跌绿，没变化不上色。
 * [onFillRate] 点“去填”（缺参考汇率），[onNewPortfolio] 点“先建一个组合”，[onOpen] 点某个组合，
 * [onUpdatePrices] 点首页卡里的“去更新”（有持仓时才有这一行）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestOverviewScreen(
    vm: InvestOverviewViewModel,
    ledgerButton: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    onFillRate: (InvestCurrency) -> Unit,
    onNewPortfolio: () -> Unit,
    onOpen: (Long) -> Unit,
    onUpdatePrices: () -> Unit,
    onCashBreakdown: () -> Unit = {},
    backupReminder: BackupAge? = null,
    onBackup: () -> Unit = {},
) {
    val ui by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        modifier = Modifier.testTag(INVEST_OVERVIEW_TAG),
        topBar = {
            TopAppBar(
                title = { ledgerButton() },
                actions = {
                    // 有金额可藏才出现
                    if (ui.loaded && !ui.failed && ui.rows.isNotEmpty()) {
                        IconButton(onClick = vm::toggleAmounts) {
                            Icon(
                                if (ui.hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (ui.hidden) "显示金额" else "隐藏金额",
                            )
                        }
                    }
                },
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                !ui.loaded -> {}
                ui.failed -> ReadFailed(vm::refresh)
                ui.rows.isEmpty() -> {
                    EmptyOverview(onNewPortfolio)
                    backupReminder?.let { BackupReminderCard(it, onBackup) }
                }
                else -> {
                    ui.missingBanner?.let { banner -> MissingBanner(banner) { ui.firstMissing?.let(onFillRate) } }
                    Hero(ui, onUpdatePrices)
                    backupReminder?.let { BackupReminderCard(it, onBackup) }
                    Distribution(ui)
                    Portfolios(ui.rows, onOpen)
                    ui.cash?.let { Positions(it.positions) }
                    if (ui.cash != null) CashBalances(ui.cash!!.balances, onCashBreakdown) else CurrencyTotals(ui.currencies)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@Composable
private fun ReadFailed(onRetry: () -> Unit) {
    Card {
        Text("读取数据出错，总览暂时显示不了", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        Button(onClick = onRetry) { Text("重试") }
    }
}

@Composable
private fun EmptyOverview(onNewPortfolio: () -> Unit) {
    Card {
        Text("还没有组合。组合是放标的的地方，名字和币种自己定，比如“股票”“基金”。", style = MaterialTheme.typography.bodyLarge)
        Button(onClick = onNewPortfolio, modifier = Modifier.fillMaxWidth()) { Text("先建一个组合") }
    }
}

@Composable
private fun MissingBanner(text: String, onFill: () -> Unit) {
    Surface(
        onClick = onFill,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("去填 ›", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hero(ui: InvestOverviewUi, onUpdatePrices: () -> Unit) {
    // 顶部卡片用蓝色渐变底（按参考图），字一律白色；涨跌色用浅一点的红绿才看得清
    val up = Color(0xFFFFB3AD)
    val down = Color(0xFFB5F0C8)
    val flat = Color.White
    fun color(tone: Tone) = when (tone) {
        Tone.UP -> up
        Tone.DOWN -> down
        Tone.FLAT -> flat
    }
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.Transparent,
        contentColor = Color.White,
    ) {
      Box(Modifier.background(Brush.verticalGradient(listOf(Color(0xFF6A8BE3), Color(0xFF4570E4))))) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(ui.title, style = MaterialTheme.typography.labelMedium)
            Text(ui.total, style = MaterialTheme.typography.headlineLarge.tabular(), fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((index, stat) in ui.heroStats.withIndex()) {
                    val label = stat.label
                    val value = stat.value
                    val align = when (index) {
                        0 -> Alignment.Start
                        1 -> Alignment.CenterHorizontally
                        else -> Alignment.End
                    }
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = align) {
                        Text(label, style = MaterialTheme.typography.labelSmall)
                        Text(
                            value.text,
                            Modifier.semantics { this[InvestTone] = value.tone },
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            fontWeight = FontWeight.Bold,
                            color = color(value.tone),
                        )
                    }
                }
            }
            ui.cash?.let {
                Text(it.holdingsLine, style = MaterialTheme.typography.labelSmall)
            }
            if (ui.cash != null || ui.priceUpdated != null) HorizontalDivider(color = Color.White.copy(alpha = 0.25f))
            ui.cash?.let {
                Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("汇兑盈亏", style = MaterialTheme.typography.bodySmall)
                    Text(
                        it.fx.text,
                        Modifier.semantics { this[InvestTone] = it.fx.tone },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = color(it.fx.tone),
                    )
                }
            }
            ui.priceUpdated?.let {
                // 放不下（字号大）时“去更新”换到下一行
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(it, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall)
                    Text(
                        "去更新 ›",
                        // 上下留白收窄，给汇兑盈亏那一行腾高度；可点区域系统仍按最小 48dp 扩展
                        Modifier.clickable(role = Role.Button, onClick = onUpdatePrices).padding(vertical = 4.dp, horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
      }
    }
}

@Composable
private fun Distribution(ui: InvestOverviewUi) {
    var byCurrency by rememberSaveable { mutableStateOf(false) }
    val items = if (byCurrency) ui.byCurrency else ui.byPortfolio
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("资产分布", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.padding(2.dp)) {
                    Segment("按组合", selected = !byCurrency) { byCurrency = false }
                    Segment("按币种", selected = byCurrency) { byCurrency = true }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            DonutChart(
                basisPoints = items.map { (it.mille ?: 0) * 10 },
                colors = items.map { paletteColor(it.colorKey) },
                centerLabel = ui.ringLabel,
                centerValue = ui.ringValue,
                diameter = 132.dp,
                thickness = 20.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in items) {
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Dot(paletteColor(item.colorKey))
                        Spacer(Modifier.width(8.dp))
                        Text(item.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (ui.hidden) MASK else InvestFormat.shareText(item.mille),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Segment(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        Modifier
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Portfolios(rows: List<OverviewRowUi>, onOpen: (Long) -> Unit) {
    val dark = isSystemInDarkTheme()
    val up = if (dark) Color(0xFFFF8A80) else Color(0xFFC64C44)
    val down = if (dark) Color(0xFF6FCF97) else Color(0xFF5A9438)
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("我的组合", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("竖线 = 目标占比", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        for (row in rows) {
            val color = paletteColor(row.colorKey)
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(row.portfolioId) }.heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Dot(color)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(row.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            row.currency.code,
                            Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    // 左边这一栏窄：放不下就缩小，不折行
                    BasicText(
                        row.shares,
                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                        maxLines = 1,
                        softWrap = false,
                        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.bodySmall.fontSize, stepSize = 0.5.sp),
                    )
                    ShareBar(row.shareMille, row.targetBp, color)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(row.marketValue, style = MaterialTheme.typography.bodyLarge.tabular(), fontWeight = FontWeight.SemiBold)
                    Text(
                        row.pl.text,
                        Modifier.semantics { this[InvestTone] = row.pl.tone },
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = when (row.pl.tone) {
                            Tone.UP -> up
                            Tone.DOWN -> down
                            Tone.FLAT -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
                Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 实际占比的横条，目标占比画一道竖线。纯展示，文字已经写在上面。 */
@Composable
private fun ShareBar(shareMille: Int?, targetBp: Int?, color: Color) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val mark = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(10.dp).clearAndSetSemantics { }) {
        val bar = 5.dp.toPx()
        val top = (size.height - bar) / 2
        val round = CornerRadius(bar / 2)
        drawRoundRect(track, Offset(0f, top), Size(size.width, bar), round)
        if (shareMille != null && shareMille > 0) {
            drawRoundRect(color, Offset(0f, top), Size(size.width * shareMille / 1000, bar), round)
        }
        if (targetBp != null) {
            val width = 2.dp.toPx()
            val x = (size.width * targetBp / 10_000 - width / 2).coerceIn(0f, size.width - width)
            drawRect(mark, Offset(x, 0f), Size(width, size.height))
        }
    }
}

/** 仓位 vs 现金（按币种）：每个币种一条横条，蓝色是持仓、灰色是现金。 */
@Composable
private fun Positions(list: List<PositionUi>) {
    Card {
        Text("仓位 vs 现金（按币种）", style = MaterialTheme.typography.titleSmall)
        for (p in list) {
            Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(p.code, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(p.total, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val track = MaterialTheme.colorScheme.surfaceVariant
                val fill = MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(10.dp).clearAndSetSemantics { }) {
                    val round = CornerRadius(size.height / 2)
                    drawRoundRect(track, Offset(0f, 0f), Size(size.width, size.height), round)
                    val bp = p.holdingsBp
                    if (bp != null && bp > 0) drawRoundRect(fill, Offset(0f, 0f), Size(size.width * bp / 10_000, size.height), round)
                }
                for ((amount, share) in listOf(p.holdings to p.holdingsShare, p.cash to p.cashShare)) {
                    Row {
                        Text(amount, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.tabular())
                        Text(share, style = MaterialTheme.typography.bodySmall.tabular())
                    }
                }
            }
        }
    }
}

/** 现金余额：替换“各币种合计”，每个币种一格，右上角“构成 ›”。 */
@Composable
private fun CashBalances(list: List<CashBalanceUi>, onBreakdown: () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("现金余额", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(
                "构成 ›",
                Modifier.clickable(role = Role.Button, onClick = onBreakdown).padding(vertical = 12.dp, horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        for (c in list) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.code, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    c.rate?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        c.balance,
                        style = MaterialTheme.typography.bodyLarge.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = if (c.negative) MaterialTheme.colorScheme.error else Color.Unspecified,
                    )
                    c.sub?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

/** 各币种合计：一行三个，放不下就换行。 */
@Composable
private fun CurrencyTotals(currencies: List<CurrencyTotalUi>) {
    Card {
        Text("各币种合计", style = MaterialTheme.typography.titleSmall)
        for (line in currencies.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in line) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                        Text(c.code, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(c.total, style = MaterialTheme.typography.bodyMedium.tabular(), fontWeight = FontWeight.SemiBold)
                        c.rate?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                repeat(3 - line.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(10.dp).background(color, RoundedCornerShape(3.dp)))
}

@Composable
private fun paletteColor(key: String): Color {
    // 现金的几块用灰蓝色（按序号换深浅），和持仓的组合色区分开
    if (key.startsWith("cash")) {
        val i = key.removePrefix("cash").toIntOrNull() ?: 0
        val tones = listOf(0xFFAEBBD6, 0xFFD3DAE8, 0xFF8E9BB8, 0xFFC0C8D8, 0xFF9DA9C2)
        return Color(tones[i % tones.size])
    }
    val color = LedgerPalette.byKey(key)
    val dark = isSystemInDarkTheme()
    // 浅色模式下，红（玫红）和绿（深绿）两个组合色换成和涨跌一致的柔和红绿
    if (!dark) when (key) {
        "rose" -> return Color(0xFFC64C44)
        "green" -> return Color(0xFF5A9438)
    }
    return Color((if (dark) color.dark else color.light).primary.toInt())
}
