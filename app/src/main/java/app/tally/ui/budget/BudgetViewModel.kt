package app.tally.ui.budget

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.budget.BudgetInput
import app.tally.core.budget.BudgetRules
import app.tally.core.money.AmountError
import app.tally.core.money.AmountFormatter
import app.tally.data.BudgetRepository
import app.tally.data.BudgetSaveResult
import app.tally.data.CategoryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一个预算输入框。categoryId 为空是总预算。 */
data class BudgetField(
    val categoryId: Long?,
    val label: String,
    val text: String,
    val error: String? = null,
    /** 分类的图标；总预算没有。 */
    val icon: String? = null,
)

data class BudgetState(
    val session: Int = -1,
    val loaded: Boolean = false,
    /** 第一项是总预算，后面是各支出一级分类。 */
    val fields: List<BudgetField> = emptyList(),
    /** 刚保存成功，还没再改过。 */
    val saved: Boolean = false,
)

/** 预算页：留空表示不设；全部填对才保存，保存后留在本页，把文字整理成存下的样子。 */
class BudgetViewModel(private val budgets: BudgetRepository, private val categories: CategoryRepository) : ViewModel() {
    private val _state = MutableStateFlow(BudgetState())
    val state: StateFlow<BudgetState> = _state.asStateFlow()

    fun open(session: Int) {
        if (_state.value.session == session) return
        _state.value = BudgetState(session = session)
        viewModelScope.launch {
            val stored = budgets.get()
            val rows = BudgetRules.editable(categories.all(), stored.categories.keys).map {
                val label = if (it.hidden) "${it.name}（已隐藏）" else it.name
                BudgetField(it.id, label, display(stored.categories[it.id]), icon = it.icon)
            }
            val total = BudgetField(null, "每月总预算", display(stored.total))
            _state.value = BudgetState(session = session, loaded = true, fields = listOf(total) + rows)
        }
    }

    fun edit(categoryId: Long?, text: String) = _state.update { st ->
        st.copy(
            fields = st.fields.map { if (it.categoryId == categoryId) it.copy(text = text, error = null) else it },
            saved = false,
        )
    }

    fun save() {
        val submitted = _state.value
        if (!submitted.loaded) return
        val parsed = submitted.fields.map { it to BudgetInput.parse(it.text) }
        if (parsed.any { it.second is BudgetInput.Invalid }) {
            _state.update { st ->
                st.copy(
                    fields = parsed.map { (field, input) -> field.copy(error = (input as? BudgetInput.Invalid)?.let { message(it.error) }) },
                    saved = false,
                )
            }
            return
        }
        val cents = parsed.associate { (field, input) -> field.categoryId to (input as? BudgetInput.Amount)?.cents }
        viewModelScope.launch {
            val result = budgets.save(cents[null], cents.entries.mapNotNull { (id, value) -> id?.let { it to value } }.toMap())
            if (result != BudgetSaveResult.Ok) return@launch
            _state.update { st ->
                // 保存期间又改了内容、或已经重新进过本页，就不动屏幕上的文字
                if (st.session != submitted.session || st.fields.map { it.text } != submitted.fields.map { it.text }) return@update st
                st.copy(fields = st.fields.map { it.copy(text = display(cents[it.categoryId]), error = null) }, saved = true)
            }
        }
    }

    private fun message(e: AmountError): String = when (e) {
        AmountError.Empty -> "请填写金额"
        AmountError.NotPositive -> "金额要大于 0"
        AmountError.TooManyDecimals -> "最多 2 位小数"
        AmountError.NotANumber -> "请输入数字"
        AmountError.OverCap -> "金额太大了"
    }

    /** 600000 → "6000"，20050 → "200.50"。 */
    private fun display(cents: Long?): String = cents?.let { AmountFormatter.formatCents(it).removeSuffix(".00") }.orEmpty()
}
