package app.tally.ui.recurring

import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryBadges
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.category.CategoryNode
import app.tally.core.category.CategoryRules
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountError
import app.tally.core.money.AmountFormatter
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.MoneyResult
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.core.recurring.RuleError
import app.tally.core.recurring.RuleStatus
import app.tally.core.recurring.RuleStatuses
import app.tally.core.stats.FixedExpenseRule
import app.tally.core.stats.MonthlyFixedExpense
import app.tally.core.stats.MonthlyFixedExpenses
import app.tally.data.RecurringRepository
import app.tally.data.RuleSaveResult
import app.tally.data.SettingsRepository
import app.tally.data.TallyDatabase
import app.tally.data.entity.RecurringRuleEntity
import app.tally.data.state
import app.tally.data.template
import app.tally.data.toNode
import app.tally.data.today
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 列表里的一条周期账。 */
data class RuleRow(
    val id: Long,
    val type: EntryType,
    val categoryLabel: String,
    val currency: Currency,
    val originalCents: Long,
    val note: String,
    val frequency: Frequency,
    val paused: Boolean,
    val status: RuleStatus,
    val icon: String,
    val colorIndex: Int,
)

/** 新增或修改中的周期账。[id] 为空是新增；[keptCategoryId] 是原来的分类（隐藏了也能继续用）。 */
data class RuleEditor(
    val id: Long? = null,
    val type: EntryType = EntryType.EXPENSE,
    val amountText: String = "",
    val currency: Currency = Currency.CNY,
    val categoryId: Long? = null,
    val keptCategoryId: Long? = null,
    val frequency: Frequency = Frequency.MONTHLY,
    val start: LocalDate,
    val note: String = "",
    val amountError: String? = null,
    val error: String? = null,
)

/** 要用户确认的事。 */
sealed interface RecurringConfirm {
    data class Delete(val id: Long) : RecurringConfirm

    /** 暂停会丢掉 [periods] 期挂着的账。[tooSmall]：挂着是因为折合不到 0.01 元，否则是缺汇率。 */
    data class DropOnPause(val id: Long, val periods: Int, val tooSmall: Boolean) : RecurringConfirm

    /** 保存会丢掉 [dropped] 期挂着的账，另有 [rewritten] 期会按新内容补记；至少一个大于 0。 */
    data class WaitingOnSave(val dropped: Int, val rewritten: Int, val tooSmall: Boolean) : RecurringConfirm
}

data class RecurringState(
    val session: Int = -1,
    val loaded: Boolean = false,
    val rows: List<RuleRow> = emptyList(),
    /** 每月固定支出；一条支出周期账都没有时为空。 */
    val fixed: MonthlyFixedExpense? = null,
    val categories: List<CategoryNode> = emptyList(),
    val editor: RuleEditor? = null,
    val confirm: RecurringConfirm? = null,
    /** 列表上的出错提示。 */
    val message: String? = null,
    /** 刚存好了第一条周期账，界面要去申请通知权限。 */
    val firstRuleSaved: Boolean = false,
)

/** 周期账页：列表、新增/修改、暂停、恢复、删除。能不能存、记哪些账都由仓库和 core 决定。 */
class RecurringViewModel(
    private val recurring: RecurringRepository,
    private val db: TallyDatabase,
    private val settings: SettingsRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(RecurringState())
    val state: StateFlow<RecurringState> = _state.asStateFlow()

    /** 正在写库，忽略连点。 */
    private var busy = false

    /** 从首页进来一次算一个会话：回到列表。同一会话（转屏、解锁回来）保留填到一半的内容。 */
    fun open(session: Int) {
        if (_state.value.session == session) return
        _state.value = RecurringState(session = session)
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val categories = db.categoryDao().getAll().map { it.toNode() }
        val byId = categories.associateBy { it.id }
        val rates = settings.rateTable()
        val today = today(clock, zone)
        val rules = db.recurringDao().getAll()
        val expenses = rules.filter { it.type == EntryType.EXPENSE }
            .map { FixedExpenseRule(it.type, it.currency, it.originalCents, it.state()) }
        val fixed = if (expenses.isEmpty()) null else MonthlyFixedExpenses.of(expenses, rates, today)
        val rows = rules.map { rule ->
            val category = byId[rule.categoryId]
            val parent = category?.parentId?.let { byId[it] }
            RuleRow(
                id = rule.id,
                type = rule.type,
                categoryLabel = listOfNotNull(parent?.name, category?.name).joinToString("·"),
                currency = rule.currency,
                originalCents = rule.originalCents,
                note = rule.note,
                frequency = rule.frequency,
                paused = rule.paused,
                status = RuleStatuses.of(rule.state(), rule.currency, rates, today, rule.originalCents),
                icon = category?.icon ?: CategoryIcons.FALLBACK,
                colorIndex = CategoryBadges.colorIndex(parent?.id ?: rule.categoryId),
            )
        }
        _state.update { it.copy(loaded = true, rows = rows, fixed = fixed, categories = categories) }
    }

    fun add() = _state.update { it.copy(editor = RuleEditor(start = today(clock, zone)), message = null) }

    fun edit(id: Long) {
        viewModelScope.launch {
            val rule = db.recurringDao().getById(id) ?: return@launch load()
            load()
            _state.update { it.copy(editor = editorFor(rule), message = null) }
        }
    }

    private fun editorFor(rule: RecurringRuleEntity) = RuleEditor(
        id = rule.id,
        type = rule.type,
        amountText = AmountFormatter.formatCents(rule.originalCents),
        currency = rule.currency,
        categoryId = rule.categoryId,
        keptCategoryId = rule.categoryId,
        frequency = rule.frequency,
        start = LocalDate.ofEpochDay(rule.startDay),
        note = rule.note,
    )

    fun closeEditor() = _state.update { it.copy(editor = null, confirm = null) }

    private fun change(f: (RuleEditor) -> RuleEditor) = _state.update { st -> st.copy(editor = st.editor?.let { f(it).copy(error = null) }) }

    fun setAmount(text: String) = change { it.copy(amountText = text, amountError = null) }

    fun setCurrency(currency: Currency) = change { it.copy(currency = currency) }

    fun setFrequency(frequency: Frequency) = change { it.copy(frequency = frequency) }

    fun setStart(start: LocalDate) = change { it.copy(start = start) }

    fun setNote(note: String) = change { it.copy(note = note) }

    /** 换收入/支出：原来的分类只在原来的类型下带回来。 */
    fun setType(type: EntryType) {
        val categories = _state.value.categories
        change { e ->
            if (e.type == type) return@change e
            val kept = e.keptCategoryId?.takeIf { id -> categories.any { it.id == id && it.type == type } }
            e.copy(type = type, categoryId = kept)
        }
    }

    /** 点一级分类。隐藏的一级分类只是因为原来的二级分类才显示，点它不改用它。 */
    fun selectParent(id: Long) {
        val st = _state.value
        change { e ->
            val selectable = CategoryRules.pickerList(st.categories, e.type).any { it.id == id }
            e.copy(categoryId = if (selectable || id == e.keptCategoryId) id else e.keptCategoryId)
        }
    }

    /** 点二级分类：选中它；再点一次回到只选一级（一级是隐藏的就不动）。 */
    fun toggleChild(id: Long) {
        val categories = _state.value.categories
        val parent = categories.firstOrNull { it.id == id }?.parentId ?: return
        change { e ->
            val usable = CategoryRules.pickerList(categories, e.type, e.keptCategoryId.takeIf { it == parent }).any { it.id == parent }
            when {
                e.categoryId != id -> e.copy(categoryId = id)
                usable -> e.copy(categoryId = parent)
                else -> e
            }
        }
    }

    fun save() = submit(confirmed = false)

    private fun submit(confirmed: Boolean) {
        val editor = _state.value.editor ?: return
        val cents = when (val r = AmountParser.parseYuanToCents(editor.amountText)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> return fail(amountError = message(r.error))
        }
        val categoryId = editor.categoryId ?: return fail(error = "请选择分类")
        val template = RecurringTemplate(editor.type, categoryId, editor.currency, cents, editor.note.trim())
        val draft = RuleDraft(template, editor.frequency, editor.start, editor.id)
        exclusively {
            val old = editor.id?.let { db.recurringDao().getById(it) }
            if (old != null && !confirmed) {
                val rates = settings.rateTable()
                val today = today(clock, zone)
                val dropped = RuleStatuses.droppedByReschedule(
                    old.state(), old.currency, rates, today, editor.frequency, editor.start, old.originalCents,
                )
                val rewritten = RuleStatuses.rewrittenBySave(
                    old.state(), old.template(), template, rates, today, editor.frequency, editor.start,
                )
                if (dropped > 0 || rewritten > 0) {
                    val tooSmall = RuleStatuses.of(old.state(), old.currency, rates, today, old.originalCents).tooSmall
                    _state.update { it.copy(confirm = RecurringConfirm.WaitingOnSave(dropped, rewritten, tooSmall)) }
                    return@exclusively
                }
            }
            val first = editor.id == null && db.recurringDao().getAll().isEmpty()
            when (val result = recurring.save(draft)) {
                is RuleSaveResult.Ok -> {
                    load()
                    _state.update { it.copy(editor = null, firstRuleSaved = first) }
                }
                is RuleSaveResult.Rejected -> fail(error = message(result.error))
                RuleSaveResult.NotFound -> {
                    load()
                    _state.update { it.copy(editor = null, message = "这条周期账已经不在了") }
                }
                RuleSaveResult.Failed -> fail(error = "没存上，请再试一次")
            }
        }
    }

    fun pause(id: Long) = exclusively {
        val rule = db.recurringDao().getById(id) ?: return@exclusively load()
        val status = RuleStatuses.of(rule.state(), rule.currency, settings.rateTable(), today(clock, zone), rule.originalCents)
        if (status.waiting > 0) {
            _state.update { it.copy(confirm = RecurringConfirm.DropOnPause(id, status.waiting, status.tooSmall)) }
        } else {
            applied(recurring.pause(id))
        }
    }

    fun resume(id: Long) = exclusively { applied(recurring.resume(id)) }

    fun askDelete(id: Long) = _state.update { it.copy(confirm = RecurringConfirm.Delete(id)) }

    fun cancelConfirm() = _state.update { it.copy(confirm = null) }

    fun confirm() {
        val confirm = _state.value.confirm ?: return
        cancelConfirm()
        when (confirm) {
            is RecurringConfirm.Delete -> exclusively {
                recurring.delete(confirm.id)
                load()
            }
            is RecurringConfirm.DropOnPause -> exclusively { applied(recurring.pause(confirm.id)) }
            is RecurringConfirm.WaitingOnSave -> submit(confirmed = true)
        }
    }

    fun notificationAsked() = _state.update { it.copy(firstRuleSaved = false) }

    private suspend fun applied(result: RuleSaveResult) {
        load()
        _state.update { it.copy(message = if (result is RuleSaveResult.Ok) null else "没操作成功，请再试一次") }
    }

    private fun exclusively(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    private fun fail(amountError: String? = null, error: String? = null) =
        _state.update { st -> st.copy(editor = st.editor?.copy(amountError = amountError, error = error)) }

    private fun message(e: AmountError): String = when (e) {
        AmountError.Empty -> "请填写金额"
        AmountError.NotPositive -> "金额要大于 0"
        AmountError.TooManyDecimals -> "最多 2 位小数"
        AmountError.NotANumber -> "请输入数字"
        AmountError.OverCap -> "金额太大了"
    }

    private fun message(e: RuleError): String = when (e) {
        RuleError.NonPositiveAmount -> "金额要大于 0"
        RuleError.OverCap -> "金额太大了"
        RuleError.UnknownCategory, RuleError.CategoryTypeMismatch -> "请选择分类"
        RuleError.StartInPast -> "首次日期要选今天或以后"
        RuleError.StartTooLate -> "首次日期太远了"
    }
}
