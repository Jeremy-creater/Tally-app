package app.tally.ui.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.stats.DailyGroups
import app.tally.core.stats.StatEntry
import app.tally.data.EntryRepository
import app.tally.data.StatsRepository
import app.tally.data.TagRepository
import app.tally.data.TallyDatabase
import app.tally.data.entity.TagEntity
import app.tally.ui.home.DayView
import app.tally.ui.home.dayViews
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 找到的账（不限月份）按天分组，补成界面上的行。 */
private suspend fun rowsFor(found: List<StatEntry>, entries: EntryRepository, db: TallyDatabase, zone: ZoneId): List<DayView> {
    val stored = entries.between(Long.MIN_VALUE, Long.MAX_VALUE).associateBy { it.id }
    return dayViews(DailyGroups.all(found, zone), stored, db.categoryDao().getAll())
}

/** [resultsFor] 是 [days] 对应的关键字；和 [query] 不一样说明还没搜完。 */
data class SearchState(val query: String = "", val resultsFor: String = "", val days: List<DayView> = emptyList())

/** 按备注搜索：匹配规则在 core 的 NoteSearch 里。 */
class SearchViewModel(
    private val stats: StatsRepository,
    private val entries: EntryRepository,
    private val db: TallyDatabase,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()
    private var job: Job? = null

    /** 从首页进来时清空上次的搜索。 */
    fun reset() {
        job?.cancel()
        _state.value = SearchState()
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        refresh()
    }

    /** 按当前关键字重新搜（改完账回来时也调用）。 */
    fun refresh() {
        job?.cancel()
        val query = _state.value.query
        job = viewModelScope.launch {
            val days = rowsFor(stats.search(query), entries, db, zone)
            _state.update { it.copy(resultsFor = query, days = days) }
        }
    }
}

data class TagViewState(
    val loaded: Boolean = false,
    val tags: List<TagEntity> = emptyList(),
    val selectedId: Long? = null,
    val expenseCents: Long = 0,
    val incomeCents: Long = 0,
    val days: List<DayView> = emptyList(),
)

/** 按标签查看：所有时间里带这个标签的账和合计（core 的 TagSummary）。 */
class TagViewViewModel(
    private val stats: StatsRepository,
    private val entries: EntryRepository,
    private val tagRepo: TagRepository,
    private val db: TallyDatabase,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(TagViewState())
    val state: StateFlow<TagViewState> = _state.asStateFlow()
    private var selectedId: Long? = null
    private var job: Job? = null

    /** 从首页进来时回到“还没选标签”。 */
    fun reset() {
        job?.cancel()
        selectedId = null
        _state.value = TagViewState()
    }

    fun select(id: Long) {
        selectedId = id
        refresh()
    }

    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            val tags = tagRepo.all()
            val tag = tags.firstOrNull { it.id == selectedId }
            val summary = tag?.let { stats.tagSummary(it.name) }
            _state.value = TagViewState(
                loaded = true,
                tags = tags,
                selectedId = tag?.id,
                expenseCents = summary?.expenseCents ?: 0,
                incomeCents = summary?.incomeCents ?: 0,
                days = summary?.let { rowsFor(it.entries, entries, db, zone) }.orEmpty(),
            )
        }
    }
}
