package app.tally.ui.auto

import app.tally.core.category.CategoryBadges
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.category.CategoryNode
import app.tally.core.category.CategoryRules
import app.tally.core.entry.EntryType
import app.tally.data.CategoryRepository
import app.tally.data.NotificationRepository
import app.tally.data.UnrecognizedNotification
import app.tally.ui.pending.CategoryChoice
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一个信任的商户、它会记到哪个分类、可以换成哪些分类。 */
data class TrustedMerchant(val name: String, val categoryLabel: String, val choices: List<CategoryChoice>)

data class AutoRecordState(
    val session: Int = -1,
    val loaded: Boolean = false,
    val enabled: Boolean = false,
    /** 读取付款页面的开关，和通知开关互不影响。 */
    val screenEnabled: Boolean = false,
    val trusted: List<TrustedMerchant> = emptyList(),
    val unrecognized: List<UnrecognizedNotification> = emptyList(),
    /** 刚复制过的那一条。 */
    val copiedId: Long? = null,
)

/** “自动记账”页：开关、信任的商户、没认出的通知。 */
class AutoRecordViewModel(
    private val notifications: NotificationRepository,
    private val categories: CategoryRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(AutoRecordState())
    val state: StateFlow<AutoRecordState> = _state.asStateFlow()
    private var job: Job? = null

    fun open(session: Int) {
        if (_state.value.session == session) return
        _state.value = AutoRecordState(session = session)
        refresh()
    }

    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            val enabled = notifications.isEnabled()
            val screenEnabled = notifications.isScreenEnabled()
            val nodes = categories.all()
            val byId = nodes.associateBy { it.id }
            fun label(c: CategoryNode) = c.parentId?.let { byId[it] }?.let { "${it.name}·${c.name}" } ?: c.name
            val trusted = notifications.trustedMerchants().map { memory ->
                val choices = CategoryRules.pickerList(nodes, EntryType.EXPENSE, keepId = memory.categoryId)
                    .map { CategoryChoice(it.id, label(it), it.icon, CategoryBadges.colorIndex(it.parentId ?: it.id)) }
                TrustedMerchant(memory.merchant, byId[memory.categoryId]?.let(::label).orEmpty(), choices)
            }
            val unrecognized = notifications.unrecognized()
            _state.update {
                it.copy(loaded = true, enabled = enabled, screenEnabled = screenEnabled, trusted = trusted, unrecognized = unrecognized)
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        // 开关点下去马上变，不等写完再读
        _state.update { it.copy(enabled = enabled) }
        change { notifications.setEnabled(enabled) }
    }

    fun setScreenEnabled(enabled: Boolean) {
        _state.update { it.copy(screenEnabled = enabled) }
        change { notifications.setScreenEnabled(enabled) }
    }

    fun cancelTrust(merchant: String) = change { notifications.cancelTrust(merchant) }

    fun setCategory(merchant: String, categoryId: Long) = change { notifications.setMerchantCategory(merchant, categoryId) }

    fun delete(id: Long) = change { notifications.deleteUnrecognized(id) }

    fun copied(id: Long) = _state.update { it.copy(copiedId = id) }

    private fun change(write: suspend () -> Unit) {
        viewModelScope.launch {
            write()
            refresh()
        }
    }
}
