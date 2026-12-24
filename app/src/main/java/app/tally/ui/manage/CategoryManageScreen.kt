package app.tally.ui.manage

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryBadges
import app.tally.ui.components.CategoryBadge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.key
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.category.CategoryNode
import app.tally.core.entry.EntryType

/** 正在做的事：新增（parentId 为空是一级）、改名、换图标、确认删除。 */
private sealed interface CategoryAction {
    data class Add(val parentId: Long?) : CategoryAction
    data class Rename(val node: CategoryNode) : CategoryAction
    data class Delete(val node: CategoryNode) : CategoryAction
    data class PickIcon(val node: CategoryNode) : CategoryAction
}

/**
 * 分类管理：支出/收入分开切换。二级分类默认收起，点一级分类展开。
 * 一级分类右侧“⋮”、二级分类整行弹出操作菜单。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryManageScreen(vm: CategoryManageViewModel, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.open() }
    val state by vm.state.collectAsStateWithLifecycle()
    var action by remember { mutableStateOf<CategoryAction?>(null) }
    var expanded by remember { mutableStateOf(emptySet<Long>()) }

    Scaffold(topBar = { BackTopBar("分类管理", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val types = listOf(EntryType.EXPENSE to "支出", EntryType.INCOME to "收入")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                types.forEachIndexed { i, (t, label) ->
                    SegmentedButton(
                        selected = state.type == t,
                        onClick = { vm.setType(t) },
                        shape = SegmentedButtonDefaults.itemShape(i, types.size),
                        icon = {},
                    ) { Text(label) }
                }
            }
            when (val a = action) {
                is CategoryAction.Add -> NameEditor(
                    title = if (a.parentId == null) "添加一级分类" else "添加二级分类",
                    initial = "",
                    onConfirm = { text, done -> vm.add(a.parentId, text, done) },
                    onDismiss = { action = null },
                )
                is CategoryAction.Rename -> NameEditor(
                    title = "改名：${a.node.name}",
                    initial = a.node.name,
                    onConfirm = { text, done -> vm.rename(a.node.id, text, done) },
                    onDismiss = { action = null },
                )
                else -> Unit
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.loaded) {
                    items(cards(state.rows, expanded), key = { it.first().id }) { parents ->
                        ListCard {
                            parents.forEachIndexed { i, parent ->
                                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                                val children = state.rows.filter { it.parentId == parent.id }
                                val open = parent.id in expanded
                                key(parent.id) {
                                    CategoryRow(
                                        node = parent,
                                        childCount = children.size,
                                        open = open,
                                        onToggle = { expanded = if (open) expanded - parent.id else expanded + parent.id },
                                        onRename = { action = CategoryAction.Rename(parent) },
                                        onPickIcon = { action = CategoryAction.PickIcon(parent) },
                                        onHide = { vm.setHidden(parent.id, !parent.hidden) },
                                        onDelete = { action = CategoryAction.Delete(parent) },
                                        onMove = { vm.move(parent.id, it) },
                                    )
                                }
                                if (!open) return@forEachIndexed
                                for (child in children) {
                                    HorizontalDivider(Modifier.padding(start = 40.dp, end = 16.dp))
                                    key(child.id) {
                                        CategoryRow(
                                            node = child,
                                            onRename = { action = CategoryAction.Rename(child) },
                                            onPickIcon = { action = CategoryAction.PickIcon(child) },
                                            onHide = { vm.setHidden(child.id, !child.hidden) },
                                            onDelete = { action = CategoryAction.Delete(child) },
                                            onMove = { vm.move(child.id, it) },
                                        )
                                    }
                                }
                                // 只有支出分类分两级
                                if (state.type == EntryType.EXPENSE) {
                                    TextButton(
                                        onClick = { action = CategoryAction.Add(parent.id) },
                                        modifier = Modifier.padding(start = 32.dp),
                                    ) {
                                        Icon(Icons.Filled.Add, contentDescription = null)
                                        Text("添加二级分类")
                                    }
                                }
                            }
                        }
                    }
                    item(key = "hint") {
                        Text(
                            "“⋮”里可以改名、换图标、隐藏、上移、下移、删除",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            BottomAddButton("添加一级分类") { action = CategoryAction.Add(null) }
        }
    }

    (action as? CategoryAction.PickIcon)?.let { a ->
        IconPickerDialog(
            node = a.node,
            onPick = { vm.setIcon(a.node.id, it); action = null },
            onDismiss = { action = null },
        )
    }

    (action as? CategoryAction.Delete)?.let { a ->
        ConfirmDeleteDialog(
            title = "删除“${a.node.name}”？",
            body = if (a.node.parentId == null) "它下面的二级分类也会一起删除。删除后不能恢复。" else "删除后不能恢复。",
            onConfirm = { vm.delete(a.node.id) },
            onDismiss = { action = null },
        )
    }

    state.message?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::dismissMessage,
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("知道了") } },
        )
    }
}

/** 一级分类分到几张卡片里：展开的自己一张，挨着的收起的合一张。 */
private fun cards(rows: List<CategoryNode>, expanded: Set<Long>): List<List<CategoryNode>> {
    val out = mutableListOf<MutableList<CategoryNode>>()
    var lastOpen = true
    for (parent in rows.filter { it.parentId == null }) {
        val open = parent.id in expanded
        if (open || lastOpen) out.add(mutableListOf(parent)) else out.last().add(parent)
        lastOpen = open
    }
    return out
}

@Composable
private fun CategoryRow(
    node: CategoryNode,
    onRename: () -> Unit,
    onPickIcon: () -> Unit,
    onHide: () -> Unit,
    onDelete: () -> Unit,
    onMove: (Int) -> Unit,
    childCount: Int = 0,
    open: Boolean = false,
    onToggle: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    val isParent = node.parentId == null
    Row(
        Modifier.fillMaxWidth().clickable { if (isParent) onToggle() else menu = true }
            .padding(start = if (isParent) 16.dp else 40.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryBadge(node.icon, CategoryBadges.colorIndex(node.parentId ?: node.id), size = if (isParent) 36.dp else 30.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                node.name,
                style = if (isParent) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                color = if (node.hidden) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            val note = when {
                node.hidden -> "已隐藏"
                childCount > 0 -> "$childCount 个二级分类"
                else -> ""
            }
            if (note.isNotEmpty()) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (isParent) {
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "操作：${node.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                fun item(label: String, onClick: () -> Unit): @Composable () -> Unit = {
                    DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onClick() })
                }
                item("改名", onRename)()
                item("换图标", onPickIcon)()
                item(if (node.hidden) "取消隐藏" else "隐藏", onHide)()
                item("上移") { onMove(-1) }()
                item("下移") { onMove(1) }()
                item("删除", onDelete)()
            }
        }
    }
}

/** 从内置的一组表情里给分类换图标；现在用的那个外面一圈绿。点一个就换好。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconPickerDialog(node: CategoryNode, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("换图标：${node.name}") },
        text = {
            FlowRow(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.Center,
            ) {
                val fontSize = with(LocalDensity.current) { 24.dp.toSp() }
                for (icon in CategoryIcons.picker) {
                    val selected = icon == node.icon
                    val ring = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
                    Box(
                        Modifier.size(48.dp).testTag("pick:$icon").border(2.dp, ring, CircleShape).clip(CircleShape)
                            .selectable(selected = selected) { onPick(icon) },
                        contentAlignment = Alignment.Center,
                    ) { Text(icon, fontSize = fontSize) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
