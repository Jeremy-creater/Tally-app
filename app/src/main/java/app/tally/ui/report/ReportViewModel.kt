package app.tally.ui.report

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.category.CategoryBadges
import app.tally.core.category.CategoryIcons
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.stats.DrillDown
import app.tally.core.stats.Period
import app.tally.core.stats.Report
import app.tally.core.stats.StatCategory
import app.tally.data.ReportData
import app.tally.data.StatsRepository
import app.tally.data.TallyDatabase
import app.tally.data.toStatCategory
import app.tally.ui.MonthSelection
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ReportTier(val label: String) { WEEK("周"), MONTH("月"), YEAR("年"), CUSTOM("自定义") }

/** 报表里列出来的一笔账。name 是它直接所属分类的名字。 */
data class ReportRow(
    val id: Long,
    val type: EntryType,
    val name: String,
    val note: String,
    val date: LocalDate,
    val cnyCents: Long,
    val currency: Currency,
    val originalCents: Long,
    val icon: String,
    val colorIndex: Int,
)

data class ReportState(
    val tier: ReportTier,
    val type: EntryType,
    val period: Period,
    val today: LocalDate,
    /** 还在读时为 null。 */
    val report: Report? = null,
    val rows: Map<Long, ReportRow> = emptyMap(),
    val categories: List<StatCategory> = emptyList(),
    val icons: Map<Long, String> = emptyMap(),
    val expandedParentId: Long? = null,
    /** 趋势图上用户点过的那根柱子；null 时标最高的一根。 */
    val selectedBar: Int? = null,
    /** 正在看哪一组记录。 */
    val drill: DrillDown? = null,
) {
    /** 当前这组记录（金额从大到小）。 */
    val drillRows: List<ReportRow>
        get() {
            val r = report ?: return emptyList()
            return drill?.select(r.ranked, categories).orEmpty().mapNotNull { rows[it.id] }
        }
}

/**
 * 报表页：看哪一档、哪一段时间、支出还是收入。数字全部来自 core 的 Report（经 StatsRepository）。
 * 没手动选过的时间段跟着今天走；“月”和记账页共用 [MonthSelection]。选过的只在 App 运行期间记住。
 */
class ReportViewModel(
    private val stats: StatsRepository,
    private val db: TallyDatabase,
    private val clock: () -> Long,
    private val zone: ZoneId,
    private val months: MonthSelection,
) : ViewModel() {
    private var tier = ReportTier.MONTH
    private var type = EntryType.EXPENSE
    private var pickedWeek: Period.Week? = null
    private var pickedYear: Int? = null
    private var pickedCustom: Period.Custom? = null
    private var job: Job? = null

    private val _state = MutableStateFlow(ReportState(tier, type, Period.Month(months.month), today()))
    val state: StateFlow<ReportState> = _state.asStateFlow()

    fun setTier(tier: ReportTier) {
        this.tier = tier
        refresh()
    }

    fun setType(type: EntryType) {
        this.type = type
        refresh()
    }

    fun previous() {
        (_state.value.period as? Period.Stepped)?.let { pick(it.previous()) }
    }

    fun next() {
        (_state.value.period as? Period.Stepped)?.let { pick(it.next()) }
    }

    /** 换回当前这一期就等于重新跟着日历走。 */
    private fun pick(period: Period.Stepped) {
        when (period) {
            is Period.Week -> pickedWeek = period.takeIf { it != Period.Week.of(today()) }
            is Period.Month -> months.pick(period.month)
            is Period.Year -> pickedYear = period.year.takeIf { it != today().year }
        }
        refresh()
    }

    /** 起止不合格（倒过来、超过 120 个月）时不理会。 */
    fun setCustom(start: LocalDate, endInclusive: LocalDate) {
        val range = Period.Custom.of(start, endInclusive) ?: return
        pickedCustom = range.takeIf { it != Period.Custom.default(today()) }
        refresh()
    }

    fun toggleParent(parentId: Long) = _state.update {
        it.copy(expandedParentId = if (it.expandedParentId == parentId) null else parentId)
    }

    fun selectBar(index: Int) = _state.update { it.copy(selectedBar = index) }

    fun open(drill: DrillDown) = _state.update { it.copy(drill = drill) }

    /** 回到报表页：记录列表不看了，时间段重新按今天定。 */
    fun showReport() {
        _state.update { it.copy(drill = null) }
        refresh()
    }

    /**
     * 重新定时间段、重新读数据。时间段或类型变了，旧数字马上清掉，免得挂在新标题下面。
     * 正看着记录列表时时间段不动（跨天也一样），回到报表页才重新定。
     * 上一次还没算完的直接取消，慢的旧结果盖不掉新的。
     */
    fun refresh() {
        val today = today()
        val shown = _state.value
        val period: Period = if (shown.drill != null) {
            shown.period
        } else {
            when (tier) {
                ReportTier.WEEK -> pickedWeek ?: Period.Week.of(today)
                ReportTier.MONTH -> Period.Month(months.month)
                ReportTier.YEAR -> Period.Year(pickedYear ?: today.year)
                ReportTier.CUSTOM -> pickedCustom ?: Period.Custom.default(today)
            }
        }
        val type = type
        _state.update {
            val same = it.period == period && it.type == type
            val kept = if (same) it else it.copy(report = null, expandedParentId = null, selectedBar = null)
            kept.copy(tier = tier, type = type, period = period, today = today)
        }
        job?.cancel()
        job = viewModelScope.launch {
            val data = stats.reportData(period, type, today, zone)
            val (rows, categories, icons) = withContext(stats.compute) {
                Triple(rows(data), data.categories.map { it.toStatCategory() }, data.categories.associate { it.id to it.icon })
            }
            _state.update { st ->
                st.copy(
                    report = data.report,
                    rows = rows,
                    categories = categories,
                    icons = icons,
                    expandedParentId = st.expandedParentId?.takeIf { id -> data.report.shares.any { it.parent.share.categoryId == id } },
                    selectedBar = st.selectedBar?.takeIf { it < data.report.trend.size },
                )
            }
        }
    }

    private fun rows(data: ReportData): Map<Long, ReportRow> {
        val byId = data.categories.associateBy { it.id }
        return data.report.ranked.associate { e ->
            val stored = data.entries.getValue(e.id)
            val category = byId[e.categoryId]
            e.id to ReportRow(
                id = e.id,
                type = e.type,
                name = category?.name.orEmpty(),
                note = e.note,
                date = Instant.ofEpochMilli(e.occurredAt).atZone(zone).toLocalDate(),
                cnyCents = e.cnyCents,
                currency = stored.currency,
                originalCents = stored.originalCents,
                icon = category?.icon ?: CategoryIcons.FALLBACK,
                colorIndex = CategoryBadges.colorIndex(category?.parentId ?: e.categoryId),
            )
        }
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
}
