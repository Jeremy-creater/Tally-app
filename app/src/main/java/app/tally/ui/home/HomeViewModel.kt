package app.tally.ui.home

import app.tally.core.category.CategoryIcons
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.budget.BudgetOverview
import app.tally.core.category.CategoryBadges
import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.core.stats.DayGroup
import app.tally.core.stats.MonthRange
import app.tally.core.stats.MonthlySummary
import app.tally.data.BudgetRepository
import app.tally.data.EntryRepository
import app.tally.data.NotificationRepository
import app.tally.data.StatsRepository
import app.tally.data.StoredEntry
import app.tally.data.TallyDatabase
import app.tally.data.entity.CategoryEntity
import app.tally.ui.MonthSelection
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** 明细里的一行账。categoryLabel 形如“餐饮·三餐”，没有二级分类时只有一级名。 */
data class EntryRow(
    val id: Long,
    val type: EntryType,
    val categoryLabel: String,
    val note: String,
    val cnyCents: Long,
    val currency: Currency,
    val originalCents: Long,
    val occurredAt: Long,
    /** 标记上的图标（分类自己的）和颜色（按一级分类）。 */
    val badgeIcon: String,
    val badgeColor: Int,
    val source: EntrySource? = null,
)

data class DayView(val date: LocalDate, val incomeCents: Long, val expenseCents: Long, val rows: List<EntryRow>)

data class HomeState(
    val month: YearMonth,
    val loaded: Boolean = false,
    val summary: MonthlySummary = MonthlySummary(0, 0, 0),
    val days: List<DayView> = emptyList(),
    /** 常用分类（和看哪个月无关）。 */
    val frequent: List<CategoryNode> = emptyList(),
    /** 本月预算；没设预算或看别的月份时为空。 */
    val budget: BudgetOverview? = null,
    /** 通知认出来、还没确认的笔数（和看哪个月无关）。 */
    val pendingCount: Int = 0,
    /** 分类 id → 图标，给预算卡用。 */
    val icons: Map<Long, String> = emptyMap(),
    /** 今天的日期和今日支出；看别的月份时为空。 */
    val today: LocalDate? = null,
    val todayCents: Long? = null,
)

/** 按天分好的账 → 界面上的行：补上分类名、币种和原币金额。首页、搜索、按标签查看共用。 */
internal fun dayViews(groups: List<DayGroup>, stored: Map<Long, StoredEntry>, categories: List<CategoryEntity>): List<DayView> {
    val byId = categories.associateBy { it.id }
    fun label(categoryId: Long): String {
        val c = byId[categoryId] ?: return ""
        val parent = c.parentId?.let { byId[it] }
        return if (parent == null) c.name else "${parent.name}·${c.name}"
    }
    return groups.map { g ->
        DayView(
            g.date,
            g.incomeCents,
            g.expenseCents,
            g.entries.map { e ->
                val found = stored[e.id]
                val s = found?.entry
                val category = byId[e.categoryId]
                EntryRow(
                    id = e.id,
                    type = e.type,
                    categoryLabel = label(e.categoryId),
                    note = e.note,
                    cnyCents = e.cnyCents,
                    currency = s?.currency ?: Currency.CNY,
                    originalCents = s?.originalCents ?: e.cnyCents,
                    occurredAt = e.occurredAt,
                    badgeIcon = category?.icon ?: CategoryIcons.FALLBACK,
                    badgeColor = CategoryBadges.colorIndex(category?.parentId ?: e.categoryId),
                    source = found?.source,
                )
            },
        )
    }
}

/** 记账页：所选月份（和报表“月”是同一个，见 [MonthSelection]）的汇总和按天明细。数字全部来自 core 的统计函数（经 StatsRepository）。 */
class HomeViewModel(
    private val stats: StatsRepository,
    private val entries: EntryRepository,
    private val db: TallyDatabase,
    private val clock: () -> Long,
    private val zone: ZoneId,
    private val budgets: BudgetRepository = BudgetRepository(db),
    private val notifications: NotificationRepository = NotificationRepository(db, clock),
    private val months: MonthSelection = MonthSelection(clock, zone),
) : ViewModel() {
    private val _state = MutableStateFlow(HomeState(months.month))
    val state: StateFlow<HomeState> = _state.asStateFlow()
    private var job: Job? = null

    fun previousMonth() = pick(_state.value.month.minusMonths(1))

    fun nextMonth() = pick(_state.value.month.plusMonths(1))

    /** 重新读数据（回到首页或回到 App 时调用）。没有选定别的月份时，跨月后换到新的当前月。 */
    fun refresh() = show(months.month)

    private fun pick(month: YearMonth) {
        months.pick(month)
        show(month)
    }

    private fun show(month: YearMonth) {
        val changed = month != _state.value.month
        if (changed) _state.update { HomeState(month, frequent = it.frequent, pendingCount = it.pendingCount) }
        job?.cancel()
        job = viewModelScope.launch {
            val summary = stats.monthly(month, zone)
            val groups = stats.daily(month, zone)
            val range = MonthRange.of(month, zone)
            val stored = entries.between(range.start, range.endExclusive).associateBy { it.id }
            val categories = db.categoryDao().getAll()
            val days = dayViews(groups, stored, categories)
            val icons = categories.associate { it.id to it.icon }
            val frequent = stats.frequentCategories(clock())
            val budget = budgets.overview(month, months.current(), zone)
            val pendingCount = notifications.pendingCount()
            val now = clock()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().takeIf { YearMonth.from(it) == month }
            val todayCents = today?.let { stats.today(now, zone) }
            _state.update { st ->
                st.copy(loaded = true, summary = summary, days = days, frequent = frequent, budget = budget, pendingCount = pendingCount, icons = icons, today = today, todayCents = todayCents)
            }
        }
    }
}
