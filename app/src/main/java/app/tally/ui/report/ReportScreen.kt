package app.tally.ui.report

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.category.CategoryBadges
import app.tally.core.category.CategoryIcons
import app.tally.core.entry.EntryType
import app.tally.core.stats.BasisPoints
import app.tally.core.stats.DrillDown
import app.tally.core.stats.Period
import app.tally.core.stats.Report
import app.tally.core.stats.ReportParent
import app.tally.core.stats.ReportShare
import app.tally.ui.components.CategoryBadge
import app.tally.ui.components.DonutChart
import app.tally.ui.components.categoryColor
import app.tally.ui.home.OneLineAmount
import app.tally.ui.theme.tabular

/**
 * 报表：周 / 月 / 年 / 自定义，支出或收入。从上到下是汇总卡、趋势柱状图、分类构成（环形图加排行）、
 * 最近 6 期、单笔最高。右上角进“按标签”。[scroll] 由外面保管，从记录列表回来时停在原处。
 */
@Composable
fun ReportScreen(
    vm: ReportViewModel,
    scroll: LazyListState,
    onTagView: () -> Unit,
    onOpen: (Long) -> Unit,
    onDrill: (DrillDown) -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    // 进来、回到 App 时重新读；跨天后没选过的时间段跟着走
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.showReport() }
    var pickingRange by rememberSaveable { mutableStateOf(false) }

    Scaffold(bottomBar = bottomBar) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            state = scroll,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TitleRow(onTagView)
                    TierTabs(state.tier, vm::setTier)
                    PeriodRow(state, vm, onPickRange = { pickingRange = true })
                }
            }
            val report = state.report ?: return@LazyColumn
            item(key = "summary") { SummaryCard(report, state) }
            if (report.count == 0) {
                item(key = "empty") {
                    ReportCard(null) {
                        Text(
                            ReportText.empty(report.period, report.type),
                            Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                item(key = "trend") {
                    ReportCard(ReportText.trendTitle(report.trendUnit, report.type)) {
                        TrendChart(report, state.selectedBar, vm::selectBar)
                    }
                }
                item(key = "shares") { SharesCard(report, state, vm::toggleParent, onDrill) }
            }
            if (report.history.any { it.cents > 0 }) {
                item(key = "history") {
                    ReportCard(ReportText.historyTitle(report.period as Period.Stepped, report.type)) {
                        HistoryChart(report, state.today)
                    }
                }
            }
            if (report.count > 0) item(key = "top") { TopCard(report, state, onOpen, onDrill) }
        }
    }

    if (pickingRange) {
        CustomRangeDialog(
            state.period.start,
            state.period.endInclusive,
            onConfirm = { start, end -> pickingRange = false; vm.setCustom(start, end) },
            onDismiss = { pickingRange = false },
        )
    }
}

@Composable
private fun TitleRow(onTagView: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("报表", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Surface(onClick = onTagView, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Sell, contentDescription = null, Modifier.size(16.dp), tint = categoryColor(0))
                Spacer(Modifier.width(6.dp))
                Text("按标签", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun TierTabs(current: ReportTier, onTier: (ReportTier) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        for (tier in ReportTier.entries) {
            val selected = tier == current
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .selectable(selected = selected, role = Role.Tab, onClick = { onTier(tier) })
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    tier.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
                Box(
                    Modifier.size(width = if (tier == ReportTier.CUSTOM) 52.dp else 28.dp, height = 3.dp)
                        .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape),
                )
            }
        }
    }
}

/** 左边换时间段，右边选支出还是收入；排不下时换行。 */
@Composable
private fun PeriodRow(state: ReportState, vm: ReportViewModel, onPickRange: () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val label = ReportText.period(state.period, state.today)
        val style = MaterialTheme.typography.titleMedium
        if (state.period is Period.Stepped) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::previous, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一期")
                }
                Text(label, style = style, fontWeight = FontWeight.Bold)
                IconButton(onClick = vm::next, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一期")
                }
            }
        } else {
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onPickRange).padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = style, fontWeight = FontWeight.Bold)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
        }
        TypePill(state.type, vm::setType)
    }
}

@Composable
private fun TypePill(current: EntryType, onType: (EntryType) -> Unit) {
    Row(Modifier.background(MaterialTheme.colorScheme.surfaceVariant, CircleShape).padding(3.dp)) {
        for (type in EntryType.entries.sortedBy { it != EntryType.EXPENSE }) {
            val selected = type == current
            Text(
                ReportText.type(type),
                Modifier.clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onType(type) })
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** 浅绿底的汇总卡：合计、日均（年是月均）、比上一期（自定义是笔数）、收支结余。 */
@Composable
private fun SummaryCard(report: Report, state: ReportState) {
    val onCard = MaterialTheme.colorScheme.onSecondaryContainer
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(ReportText.title(report.period, report.type, state.today), style = MaterialTheme.typography.titleSmall, color = onCard)
            OneLineAmount(
                ReportText.money(report.totalCents),
                MaterialTheme.typography.displayMedium.tabular(),
                onCard,
                46.sp,
                Modifier.testTag("report-total"),
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val cell = Modifier.weight(1f)
                Cell(ReportText.averageLabel(report.period, report.type), report.averageCents?.let(ReportText::money) ?: "—", cell)
                val period = report.period
                val comparison = report.comparison
                if (period is Period.Stepped && comparison != null) {
                    Cell(ReportText.comparisonLabel(period, state.today), ReportText.comparison(comparison), cell, ReportText.spoken(comparison))
                } else {
                    Cell("记账笔数", "${report.count}", cell)
                }
                Cell("收支结余", ReportText.balance(report.balanceCents), cell)
            }
        }
    }
}

@Composable
private fun Cell(label: String, value: String, modifier: Modifier, spoken: String? = null) {
    val color = MaterialTheme.colorScheme.onSecondaryContainer
    Column(modifier.semantics(mergeDescendants = true) { if (spoken != null) contentDescription = spoken }) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        val style = MaterialTheme.typography.titleMedium.tabular()
        OneLineAmount(value, style, color, style.fontSize)
    }
}

@Composable
private fun ReportCard(title: String?, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            content()
        }
    }
}

private fun colorIndexOf(parent: ReportParent) = CategoryBadges.colorIndex(parent.parent.share.categoryId)

@Composable
private fun SharesCard(
    report: Report,
    state: ReportState,
    onToggle: (Long) -> Unit,
    onDrill: (DrillDown) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
            Text("分类构成", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                DonutChart(
                    report.shares.map { it.parent.share.basisPoints },
                    report.shares.map { categoryColor(colorIndexOf(it)) },
                    "${ReportText.type(report.type)}合计",
                    ReportText.money(report.totalCents),
                    Modifier.testTag("donut"),
                )
            }
            for (parent in report.shares) {
                val id = parent.parent.share.categoryId
                val only = parent.children.singleOrNull()?.share?.unsplit == true
                val expanded = !only && state.expandedParentId == id
                val color = colorIndexOf(parent)
                fun icon(s: ReportShare) = state.icons[s.share.categoryId] ?: CategoryIcons.FALLBACK
                // 只有“未细分”的（比如收入）没什么可展开的，直接看记录
                ShareRow(parent.parent, icon(parent.parent), color, 40.dp, 14.dp, expanded) {
                    if (only) onDrill(DrillDown.Parent(id)) else onToggle(id)
                }
                if (expanded) {
                    for (child in parent.children) {
                        ShareRow(child, icon(child), color, 28.dp, 34.dp, null) { onDrill(DrillDown.Direct(child.share.categoryId)) }
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { onDrill(DrillDown.Parent(id)) }.padding(start = 74.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("全部明细", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Chevron(false)
                    }
                }
            }
        }
    }
}

@Composable
private fun Chevron(open: Boolean) {
    Icon(
        if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        Modifier.size(18.dp),
        tint = MaterialTheme.colorScheme.outline,
    )
}

/** 排行里的一行：图标、名字、几笔和占比、同色的占比条、金额。 */
@Composable
private fun ShareRow(
    share: ReportShare,
    icon: String,
    colorIndex: Int,
    badge: Dp,
    start: Dp,
    expanded: Boolean?,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = start, end = 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryBadge(icon, colorIndex, size = badge)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(share.share.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Text(
                    "${share.count}笔 · ${share.percentText}",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(Modifier.fillMaxWidth().height(5.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)) {
                val fraction = share.share.basisPoints.toFloat() / BasisPoints.WHOLE
                Box(Modifier.fillMaxWidth(fraction.coerceAtLeast(0.01f)).height(5.dp).background(categoryColor(colorIndex), CircleShape))
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(ReportText.money(share.share.cents), style = MaterialTheme.typography.bodyLarge.tabular(), fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(2.dp))
        Chevron(expanded == true)
    }
}

@Composable
private fun TopCard(report: Report, state: ReportState, onOpen: (Long) -> Unit, onDrill: (DrillDown) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
            Text("单笔最高", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            for (entry in report.top) {
                val row = state.rows[entry.id] ?: continue
                ReportRecordRow(row, state.today, "top-row") { onOpen(row.id) }
            }
            Row(
                Modifier.fillMaxWidth().clickable { onDrill(DrillDown.All) }.padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("查看全部", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Chevron(false)
            }
        }
    }
}
