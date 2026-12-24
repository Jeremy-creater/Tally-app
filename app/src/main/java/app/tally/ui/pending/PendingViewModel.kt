package app.tally.ui.pending

import app.tally.core.category.CategoryBadges
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.category.CategoryNode
import app.tally.core.category.CategoryRules
import app.tally.core.entry.EntryError
import app.tally.core.money.AmountError
import app.tally.core.money.AmountFormatter
import app.tally.core.money.AmountParser
import app.tally.core.money.MoneyResult
import app.tally.data.CategoryRepository
import app.tally.data.ConfirmResult
import app.tally.data.Confirmation
import app.tally.data.NotificationRepository
import app.tally.data.PendingItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 分类菜单里的一项。label 形如“餐饮·三餐”。 */
data class CategoryChoice(val id: Long, val label: String, val icon: String, val colorIndex: Int)

/** 待确认的一笔和它现在填的内容。 */
data class PendingRow(
    val item: PendingItem,
    val amountText: String,
    val categoryId: Long?,
    val categoryLabel: String?,
    val choices: List<CategoryChoice>,
    val note: String,
    val trust: Boolean,
    val error: String?,
)

data class PendingState(val session: Int = -1, val loaded: Boolean = false, val rows: List<PendingRow> = emptyList())

/** 用户改过的内容；null 表示没改过，跟着读出来的默认值走。 */
private data class Edit(
    val amountText: String? = null,
    val categoryId: Long? = null,
    val note: String? = null,
    val trust: Boolean? = null,
    val error: String? = null,
)

/** 待确认页：逐笔改分类、金额、备注后确认，或者忽略。后台又进来通知时重新读，改过的内容保留。 */
class PendingViewModel(
    private val notifications: NotificationRepository,
    private val categories: CategoryRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(PendingState())
    val state: StateFlow<PendingState> = _state.asStateFlow()

    private var items: List<PendingItem> = emptyList()
    private var nodes: List<CategoryNode> = emptyList()
    private val edits = mutableMapOf<Long, Edit>()
    private var job: Job? = null

    /** 每次进页面是一个新的会话：上次没提交的修改丢掉（恢复备份后编号会重复使用）。 */
    fun open(session: Int) {
        if (_state.value.session == session) return
        edits.clear()
        _state.value = PendingState(session = session)
        refresh()
    }

    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            items = notifications.pending()
            nodes = categories.all()
            edits.keys.retainAll(items.map { it.id }.toSet())
            render(loaded = true)
        }
    }

    fun setAmount(id: Long, text: String) = edit(id) { it.copy(amountText = text, error = null) }

    fun setCategory(id: Long, categoryId: Long) = edit(id) { it.copy(categoryId = categoryId, error = null) }

    fun setNote(id: Long, text: String) = edit(id) { it.copy(note = text) }

    fun setTrust(id: Long, trust: Boolean) = edit(id) { it.copy(trust = trust) }

    fun confirm(id: Long) {
        val row = _state.value.rows.firstOrNull { it.item.id == id } ?: return
        val cents = when (val r = AmountParser.parseYuanToCents(row.amountText)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> return edit(id) { it.copy(error = message(r.error)) }
        }
        viewModelScope.launch {
            // 重复点击：第二次查不到这一笔，什么都不会多记
            when (val result = notifications.confirm(id, Confirmation(row.categoryId, cents, row.note, row.trust))) {
                is ConfirmResult.Ok, ConfirmResult.NotFound -> refresh()
                is ConfirmResult.Rejected -> edit(id) { it.copy(error = message(result.error)) }
                ConfirmResult.Failed -> edit(id) { it.copy(error = "没记上，请再试一次") }
            }
        }
    }

    fun ignore(id: Long) {
        viewModelScope.launch {
            notifications.ignore(id)
            refresh()
        }
    }

    private fun edit(id: Long, change: (Edit) -> Edit) {
        edits[id] = change(edits[id] ?: Edit())
        render(loaded = _state.value.loaded)
    }

    private fun render(loaded: Boolean) {
        val byId = nodes.associateBy { it.id }
        fun label(c: CategoryNode) = c.parentId?.let { byId[it] }?.let { "${it.name}·${c.name}" } ?: c.name
        val rows = items.map { item ->
            val edit = edits[item.id] ?: Edit()
            val categoryId = edit.categoryId ?: item.categoryId
            PendingRow(
                item = item,
                amountText = edit.amountText ?: AmountFormatter.formatCents(item.cents),
                categoryId = categoryId,
                categoryLabel = byId[categoryId]?.let(::label),
                // 猜出来的分类即使隐藏了也能选回去
                choices = CategoryRules.pickerList(nodes, item.type, keepId = item.categoryId)
                    .map { CategoryChoice(it.id, label(it), it.icon, CategoryBadges.colorIndex(it.parentId ?: it.id)) },
                note = edit.note ?: item.merchant,
                trust = edit.trust ?: item.trusted,
                error = edit.error,
            )
        }
        _state.value = _state.value.copy(loaded = loaded, rows = rows)
    }

    private fun message(e: AmountError): String = when (e) {
        AmountError.Empty -> "请填写金额"
        AmountError.NotPositive -> "金额要大于 0"
        AmountError.TooManyDecimals -> "最多 2 位小数"
        AmountError.NotANumber -> "请输入数字"
        AmountError.OverCap -> "金额太大了"
    }

    private fun message(e: EntryError): String = when (e) {
        EntryError.NoCategory -> "请选一个分类"
        EntryError.NonPositiveAmount -> "金额要大于 0"
        EntryError.OverCap -> "金额太大了"
        else -> "这个分类现在不能用，请换一个"
    }
}
