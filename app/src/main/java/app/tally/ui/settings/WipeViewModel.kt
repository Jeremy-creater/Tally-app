package app.tally.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.wipe.WipeConfirmation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 设置页“清空全部记录”的状态（收支账本和投资账本共用）。确认步骤由 core 的 [WipeConfirmation] 决定；
 * [asking] 为 true 时显示第一步的提醒对话框，[text] 是第二步输入框里的文字，[done] 表示刚清空完。
 */
data class WipeState(
    val session: Int = -1,
    val step: WipeConfirmation = WipeConfirmation.Idle,
    val asking: Boolean = false,
    val text: String = "",
    val working: Boolean = false,
    val done: Boolean = false,
) {
    val canConfirm: Boolean get() = step == WipeConfirmation.Ready && !working
}

/** [wipe] 是清空当前账本的动作。 */
class WipeViewModel(private val wipe: suspend () -> Unit) : ViewModel() {
    private val _state = MutableStateFlow(WipeState())
    val state: StateFlow<WipeState> = _state.asStateFlow()

    /** 每次进入设置页重新开始，不带上次没做完的确认。 */
    fun open(session: Int) {
        if (_state.value.session != session) _state.value = WipeState(session = session)
    }

    fun start() = _state.update { it.copy(asking = true, done = false) }

    fun continueFirst() = _state.update { it.copy(asking = false, step = it.step.confirmFirst(), text = "") }

    fun edit(text: String) = _state.update { it.copy(text = text, step = it.step.submit(text)) }

    /** 任何一步取消：回到起点，清掉已输入的文字。 */
    fun cancel() = _state.update { it.copy(step = it.step.cancel(), asking = false, text = "") }

    fun confirm() {
        val s = _state.value
        if (!s.canConfirm) return
        _state.value = s.copy(working = true)
        viewModelScope.launch {
            wipe()
            _state.value = WipeState(session = s.session, done = true)
        }
    }
}
