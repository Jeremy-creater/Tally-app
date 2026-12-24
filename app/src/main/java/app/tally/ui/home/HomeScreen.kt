package app.tally.ui.home

import app.tally.core.backup.BackupAge
import app.tally.ui.backup.BackupReminderCard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.category.CategoryBadges
import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountFormatter
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.ui.Labels
import app.tally.ui.components.CategoryBadge
import app.tally.ui.components.CategoryName
import app.tally.ui.components.MonthSwitcher
import app.tally.ui.theme.AmountColors
import app.tally.ui.theme.tabular
import java.time.Instant
import java.time.ZoneId

private fun money(cents: Long) = AmountFormatter.formatGrouped(cents)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    zone: ZoneId,
    onOpen: (Long) -> Unit,
    onSearch: () -> Unit,
    onQuickAdd: (Long) -> Unit,
    onPending: () -> Unit,
    bottomBar: @Composable () -> Unit,
    ledgerButton: (@Composable () -> Unit)? = null,
    backupReminder: BackupAge? = null,
    onBackup: () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    // 进入首页、从后台回到 App 时都重新读（首次进入时也会补发 ON_RESUME）
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                // 左上角的账本名（点它换账本），和换月同一行，不多占高度
                navigationIcon = { if (ledgerButton != null) Box(Modifier.padding(start = 8.dp).widthIn(max = 128.dp)) { ledgerButton() } },
                title = { MonthSwitcher(state.month, vm::previousMonth, vm::nextMonth) },
                actions = {
                    IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, contentDescription = "搜索") }
                },
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 待确认、汇总、备份提醒放在同一项里：前后两张是读完数据才出现的，单独一项会插到屏幕上方看不见的地方
            item(key = "top") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.pendingCount > 0) PendingCountCard(state.pendingCount, onPending)
                    SummaryCard(state)
                    backupReminder?.let { BackupReminderCard(it, onBackup) }
                }
            }
            state.budget?.let { item(key = "budget") { BudgetCard(it, state.icons) } }
            if (state.frequent.isNotEmpty()) item(key = "frequent") { FrequentRow(state.frequent, onQuickAdd) }
            if (state.loaded && state.days.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "这个月还没有记录",
                        Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            for (day in state.days) {
                item(key = "day-${day.date}") {
                    val title = if (day.date == state.today) "${day.date.monthValue}月${day.date.dayOfMonth}日 今日" else Labels.day(day.date)
                    DayCard(day, zone, onOpen, title)
                }
            }
        }
    }
}

@Composable
private fun PendingCountCard(count: Int, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("待确认 $count 笔", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text("点这里确认或忽略", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

/** 浅绿底的大卡片：看当月时最大的是今日支出，下面并排本月支出、本月收入、结余。 */
@Composable
private fun SummaryCard(state: HomeState) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
            val onCard = MaterialTheme.colorScheme.onSecondaryContainer
            state.todayCents?.let { today ->
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text("今日支出", style = MaterialTheme.typography.titleSmall, color = onCard)
                    OneLineAmount(money(today), MaterialTheme.typography.displayMedium.tabular(), onCard, 46.sp)
                }
                Spacer(Modifier.height(12.dp))
            }
            val prefix = if (state.todayCents != null) "本月" else null
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SummaryCell("支出", state.summary.expenseCents, onCard, Modifier.weight(1f), prefix)
                SummaryCell("收入", state.summary.incomeCents, AmountColors.income, Modifier.weight(1f), prefix)
                SummaryCell("结余", state.summary.balanceCents, onCard, Modifier.weight(1f))
            }
        }
    }
}

/** 一格合计：标签和金额读屏时连在一起。[prefix] 和标签连着显示（如“本月”+“支出”）。 */
@Composable
internal fun SummaryCell(label: String, cents: Long, color: Color, modifier: Modifier = Modifier, prefix: String? = null) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Row {
            val style = MaterialTheme.typography.labelMedium
            val labelColor = MaterialTheme.colorScheme.onSecondaryContainer
            prefix?.let { Text(it, style = style, color = labelColor) }
            Text(label, style = style, color = labelColor)
        }
        val style = MaterialTheme.typography.titleMedium.tabular()
        OneLineAmount(money(cents), style, color, style.fontSize)
    }
}

/** 加粗的合计金额：永远一行，放不下就缩小字号，不把一个数拆成两行。记账页和报表页共用。 */
@Composable
internal fun OneLineAmount(text: String, style: TextStyle, color: Color, maxSize: TextUnit, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        style = style,
        fontWeight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = maxSize, stepSize = 0.5.sp),
    )
}

/** 常用分类：点一个直接记这一类的支出。一排放下，不横向滚动。 */
@Composable
private fun FrequentRow(categories: List<CategoryNode>, onPick: (Long) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp)) {
            for (c in categories) {
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { onPick(c.id) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CategoryBadge(c.icon, CategoryBadges.colorIndex(c.parentId ?: c.id))
                    CategoryName(c.name, MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** 一天一张白卡片：日期和当天的支出、收入合计，下面是这天的账。记账页、搜索、按标签查看共用。 */
@Composable
internal fun DayCard(day: DayView, zone: ZoneId, onOpen: (Long) -> Unit, title: String) {
    Card(Modifier.fillMaxWidth().testTag("day-${day.date}")) {
        // 一行放不下时合计换到日期下面
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val grey = MaterialTheme.colorScheme.onSurfaceVariant
            Text(title, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelLarge, color = grey)
            Text("支 ${money(day.expenseCents)}  收 ${money(day.incomeCents)}", style = MaterialTheme.typography.labelMedium.tabular(), color = grey)
        }
        day.rows.forEachIndexed { i, row ->
            if (i > 0) {
                HorizontalDivider(Modifier.padding(start = 66.dp, end = 14.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
            EntryRowView(row, zone, onClick = { onOpen(row.id) })
        }
        Spacer(Modifier.height(4.dp))
    }
}

private fun sourceLabel(source: EntrySource): String = when (source) {
    EntrySource.WECHAT -> "微信自动记账"
    EntrySource.ALIPAY -> "支付宝自动记账"
}

@Composable
private fun SourceTag(source: EntrySource) {
    val color = MaterialTheme.colorScheme.primary
    Text(
        sourceLabel(source),
        Modifier.border(BorderStroke(0.8.dp, color.copy(alpha = 0.6f)), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
    )
}

@Composable
private fun EntryRowView(row: EntryRow, zone: ZoneId, onClick: () -> Unit) {
    val time = Instant.ofEpochMilli(row.occurredAt).atZone(zone).toLocalTime()
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryBadge(row.badgeIcon, row.badgeColor)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                row.categoryLabel,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = listOf("%02d:%02d".format(time.hour, time.minute), row.note).filter { it.isNotBlank() }.joinToString(" | ")
            // 来源标签放第二行，不挤分类名；和时间备注排不下时再换行
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                row.source?.let { SourceTag(it) }
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            val income = row.type == EntryType.INCOME
            Text(
                (if (income) "+" else "-") + money(row.cnyCents),
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = if (income) AmountColors.income else MaterialTheme.colorScheme.onSurface,
            )
            if (row.currency != Currency.CNY) {
                Text(
                    "${Labels.currency(row.currency)} ${money(row.originalCents)}",
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
