package app.tally.ui.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType
import app.tally.core.tag.TagRenameResult
import app.tally.data.CategoryRepository
import app.tally.data.CategoryResult
import app.tally.data.TagRepository
import app.tally.data.entity.TagEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CategoryManageState(
    val type: EntryType = EntryType.EXPENSE,
    val loaded: Boolean = false,
    /** 一级后面跟它的二级，含隐藏的。 */
    val rows: List<CategoryNode> = emptyList(),
    /** 弹出来告诉用户的话（例如分类在用不能删）。 */
    val message: String? = null,
)

/** 分类管理页：结果都来自 [CategoryRepository]，这里只把失败原因翻成中文。 */
class CategoryManageViewModel(private val repo: CategoryRepository) : ViewModel() {
    private val _state = MutableStateFlow(CategoryManageState())
    val state: StateFlow<CategoryManageState> = _state.asStateFlow()

    fun open() = reload()

    fun setType(type: EntryType) {
        _state.value = _state.value.copy(type = type)
        reload()
    }

    /** 新增；[onResult] 收到 null 表示成功，否则是错误提示。 */
    fun add(parentId: Long?, text: String, onResult: (String?) -> Unit) = launch {
        onResult(messageFor(repo.add(_state.value.type, parentId, text)))
    }

    fun rename(id: Long, text: String, onResult: (String?) -> Unit) = launch {
        onResult(messageFor(repo.rename(id, text)))
    }

    fun setHidden(id: Long, hidden: Boolean) = launch { repo.setHidden(id, hidden) }

    fun setIcon(id: Long, icon: String) = launch { repo.setIcon(id, icon) }

    fun delete(id: Long) = launch {
        messageFor(repo.delete(id))?.let { _state.value = _state.value.copy(message = it) }
    }

    /** 在同一级里上移（-1）或下移（+1）；已经在头或尾就不动。 */
    fun move(id: Long, by: Int) = launch {
        val rows = _state.value.rows
        val self = rows.single { it.id == id }
        val siblings = rows.filter { it.parentId == self.parentId }
        val to = siblings.indexOf(self) + by
        if (to in siblings.indices) repo.move(id, to)
    }

    fun dismissMessage() {
        _state.value = _state.value.copy(message = null)
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch {
            block()
            refresh()
        }
    }

    private fun reload() {
        viewModelScope.launch { refresh() }
    }

    private suspend fun refresh() {
        val type = _state.value.type
        val rows = repo.manageList(type)
        if (_state.value.type == type) _state.value = _state.value.copy(loaded = true, rows = rows)
    }

    private fun messageFor(r: CategoryResult): String? = when (r) {
        is CategoryResult.Ok -> null
        CategoryResult.Blank -> "名称不能为空"
        CategoryResult.TooLong -> "最多 20 个字"
        CategoryResult.Duplicate -> "已有同名分类"
        CategoryResult.InUse -> "这个分类下还有记录，不能删除，可以改为隐藏"
        CategoryResult.UsedByRecurring -> "有周期账在用这个分类，不能删除。请先修改或删除那条周期账"
    }
}

data class TagManageState(
    val loaded: Boolean = false,
    val tags: List<TagEntity> = emptyList(),
    /** 标签 id → 用在几笔账上。 */
    val uses: Map<Long, Int> = emptyMap(),
)

/** 标签管理页：新增、改名、删除（删除只去掉账上的标签，账不删）。 */
class TagManageViewModel(private val repo: TagRepository) : ViewModel() {
    private val _state = MutableStateFlow(TagManageState())
    val state: StateFlow<TagManageState> = _state.asStateFlow()

    fun open() {
        viewModelScope.launch { refresh() }
    }

    /** 新增；[onResult] 收到 null 表示成功，否则是错误提示。 */
    fun add(text: String, onResult: (String?) -> Unit) = submit(onResult) { repo.add(text) }

    fun rename(id: Long, text: String, onResult: (String?) -> Unit) = submit(onResult) { repo.rename(id, text) }

    private fun submit(onResult: (String?) -> Unit, action: suspend () -> TagRenameResult) {
        viewModelScope.launch {
            val msg = when (action()) {
                is TagRenameResult.Ok, TagRenameResult.Unchanged -> null
                TagRenameResult.Blank -> "名称不能为空"
                TagRenameResult.Duplicate -> "已有同名标签"
            }
            refresh()
            onResult(msg)
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            repo.delete(id)
            refresh()
        }
    }

    private suspend fun refresh() {
        _state.value = TagManageState(loaded = true, tags = repo.all(), uses = repo.uses())
    }
}
