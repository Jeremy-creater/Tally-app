package app.tally.ui.record

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.entry.EntryDraft
import app.tally.core.entry.EntryError
import app.tally.core.entry.EntryResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryValidator
import app.tally.core.money.AmountFormatter
import app.tally.core.money.AmountKeypad
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.KeypadAction
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateTable
import app.tally.core.tag.TagName
import app.tally.core.tag.TagNameResult
import app.tally.data.EntryRepository
import app.tally.data.SettingsRepository
import app.tally.data.StoredEntry
import app.tally.data.TagIdResult
import app.tally.data.TagRepository
import app.tally.data.TallyDatabase
import app.tally.data.entity.CategoryEntity
import app.tally.data.toRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class CategoryOption(val id: Long, val name: String, val icon: String)

data class RecordState(
    val session: Int = -1,
    val loaded: Boolean = false,
    val editing: Boolean = false,
    val type: EntryType = EntryType.EXPENSE,
    val amountText: String = "",
    val currency: Currency = Currency.CNY,
    val categoryId: Long? = null,
    val selectedParentId: Long? = null,
    val parents: List<CategoryOption> = emptyList(),
    val children: List<CategoryOption> = emptyList(),
    val occurredAt: Long = 0,
    /** 现在是哪一年（按 App 的时钟和时区）；日期是今年的就不写年。 */
    val currentYear: Int = 0,
    val note: String = "",
    val selectedTags: List<String> = emptyList(),
    val allTags: List<String> = emptyList(),
    val hint: String? = null,
    val cnyPreview: String? = null,
    val canSave: Boolean = false,
    val confirmingDelete: Boolean = false,
    val finished: Boolean = false,
)

/**
 * 记一笔 / 修改一笔。填写内容是 core 的 [EntryDraft]；能不能存、存什么，全由 [EntryValidator] 决定，
 * 这里只把结果翻成界面状态和中文提示。
 */
class RecordViewModel(
    private val entries: EntryRepository,
    private val tagRepo: TagRepository,
    private val settings: SettingsRepository,
    private val db: TallyDatabase,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(RecordState())
    val state: StateFlow<RecordState> = _state.asStateFlow()

    private var categories: List<CategoryEntity> = emptyList()
    private var rates = RateTable(usd = null)
    private var lastUsed: Map<EntryType, Long?> = emptyMap()
    private var stored: StoredEntry? = null
    private var draft = EntryDraft(categoryId = null, occurredAt = 0)
    private var amountText = ""
    private var allTags: List<String> = emptyList()
    private var confirmingDelete = false
    private var busy = false
    private var finished = false

    /** 进入记账页。同一次会话（session）重复调用不会清掉已填的内容（例如屏幕旋转）。 */
    fun open(session: Int, editId: Long?, presetCategoryId: Long? = null) {
        if (_state.value.session == session) return
        _state.value = RecordState(session = session)
        stored = null
        confirmingDelete = false
        busy = false
        finished = false
        viewModelScope.launch {
            categories = db.categoryDao().getAll()
            rates = settings.rateTable()
            lastUsed = settings.lastUsedCategories()
            allTags = db.tagDao().getAll().map { it.name }
            val existing = editId?.let { entries.getById(it) }
            if (editId != null && existing == null) {
                _state.value = RecordState(session = session, finished = true)
                return@launch
            }
            stored = existing
            draft = existing?.let { EntryDraft.from(it.entry) }
                ?: EntryDraft.new(clock(), lastUsed, refs()).let { d ->
                    // 从首页常用分类进来的，用点的那个，不用上次的
                    if (presetCategoryId == null) d else d.copy(categoryId = presetCategoryId)
                }
            amountText = existing?.let { AmountFormatter.formatCents(it.entry.originalCents) } ?: ""
            publish(session)
        }
    }

    fun press(action: KeypadAction) {
        amountText = AmountKeypad.reduce(amountText, action)
        publish()
    }

    fun setType(type: EntryType) {
        if (type == draft.type) return
        draft = draft.switchType(type, lastUsed, refs())
        publish()
    }

    /** 点一级分类：选中它（清掉二级）。 */
    fun selectParent(id: Long) {
        draft = draft.copy(categoryId = id)
        publish()
    }

    /** 点二级分类：选中它；再点一次取消，回到只选一级。 */
    fun toggleChild(id: Long) {
        val parent = _state.value.selectedParentId ?: return
        draft = draft.copy(categoryId = if (draft.categoryId == id) parent else id)
        publish()
    }

    fun setCurrency(currency: Currency) {
        draft = draft.copy(currency = currency)
        publish()
    }

    fun setNote(note: String) {
        draft = draft.copy(note = note)
        publish()
    }

    fun setDate(date: LocalDate) {
        val current = Instant.ofEpochMilli(draft.occurredAt).atZone(zone)
        draft = draft.copy(occurredAt = date.atTime(current.toLocalTime()).atZone(zone).toInstant().toEpochMilli())
        publish()
    }

    fun setTime(hour: Int, minute: Int) {
        val current = Instant.ofEpochMilli(draft.occurredAt).atZone(zone)
        draft = draft.copy(occurredAt = current.toLocalDate().atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli())
        publish()
    }

    fun toggleTag(name: String) {
        draft = draft.copy(tags = if (name in draft.tags) draft.tags - name else draft.tags + name)
        publish()
    }

    /** 现场新建标签（已有同名的就用已有的），并给这笔账选上。 */
    fun createTag(raw: String) {
        val name = (TagName.normalize(raw) as? TagNameResult.Ok)?.name ?: return
        viewModelScope.launch {
            if (tagRepo.getOrCreate(name) !is TagIdResult.Ok) return@launch
            allTags = db.tagDao().getAll().map { it.name }
            if (name !in draft.tags) draft = draft.copy(tags = draft.tags + name)
            publish()
        }
    }

    fun save() {
        val entry = (validate() as? EntryResult.Ok)?.entry ?: return
        if (busy) return
        busy = true
        publish()
        viewModelScope.launch {
            val s = stored
            if (s == null) entries.add(entry) else entries.update(s.id, entry)
            finished = true
            publish()
        }
    }

    fun requestDelete() { confirmingDelete = true; publish() }

    fun cancelDelete() { confirmingDelete = false; publish() }

    fun confirmDelete() {
        val s = stored ?: return
        if (busy) return
        busy = true
        confirmingDelete = false
        publish()
        viewModelScope.launch {
            entries.delete(s.id)
            finished = true
            publish()
        }
    }

    private fun refs() = categories.map { it.toRef() }

    private fun amountCents(): Long = when (val r = AmountParser.parseYuanToCents(amountText)) {
        is MoneyResult.Ok -> r.value
        is MoneyResult.Err -> 0
    }

    private fun validate(): EntryResult {
        val d = draft.copy(amountCents = amountCents())
        val s = stored
        return if (s == null) EntryValidator.validate(d, refs(), rates) else EntryValidator.revalidateEdit(s.entry, d, refs(), rates)
    }

    private fun publish(session: Int = _state.value.session) {
        val byId = categories.associateBy { it.id }
        val current = draft.categoryId?.let { byId[it] }
        val parentId = current?.let { it.parentId ?: it.id }
        fun visible(c: CategoryEntity) = !c.hidden || c.id == parentId || c.id == draft.categoryId
        val parents = categories.filter { it.parentId == null && it.type == draft.type && visible(it) }
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))
            .map { CategoryOption(it.id, it.name, it.icon) }
        val children = parentId?.let { pid ->
            categories.filter { it.parentId == pid && visible(it) }
                .sortedWith(compareBy({ it.sortOrder }, { it.id }))
                .map { CategoryOption(it.id, it.name, it.icon) }
        }.orEmpty()
        val result = validate()
        val error = (result as? EntryResult.Err)?.error
        val ok = (result as? EntryResult.Ok)?.entry
        _state.value = RecordState(
            session = session,
            loaded = true,
            editing = stored != null,
            type = draft.type,
            amountText = amountText,
            currency = draft.currency,
            categoryId = draft.categoryId,
            selectedParentId = parentId,
            parents = parents,
            children = children,
            occurredAt = draft.occurredAt,
            currentYear = Instant.ofEpochMilli(clock()).atZone(zone).year,
            note = draft.note,
            selectedTags = draft.tags,
            allTags = (allTags + draft.tags).distinct(),
            hint = error?.takeUnless { it == EntryError.NonPositiveAmount && amountText.isEmpty() }?.let(::hintFor),
            cnyPreview = ok?.takeIf { it.currency != Currency.CNY }?.let { AmountFormatter.formatGrouped(it.cnyCents) },
            canSave = ok != null && !busy,
            confirmingDelete = confirmingDelete,
            finished = finished,
        )
    }

    private fun hintFor(error: EntryError): String = when (error) {
        EntryError.NonPositiveAmount -> "请输入金额"
        EntryError.OverCap -> "金额太大了"
        EntryError.NoCategory, EntryError.UnknownCategory, EntryError.CategoryTypeMismatch -> "请选择分类"
        EntryError.CategoryHidden -> "这个分类已隐藏，请换一个"
        is EntryError.MissingRate -> "请先在设置里填写美元汇率"
        EntryError.RoundsToZero -> "折合人民币不到 0.01 元，无法记账"
    }
}
