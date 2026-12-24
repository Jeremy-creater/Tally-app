package app.tally.ui.manage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.data.entity.TagEntity

/** 标签管理：新增标签；列出全部标签，点一行可以改名或删除（删除前确认）。 */
@Composable
fun TagManageScreen(vm: TagManageViewModel, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.open() }
    val state by vm.state.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<TagEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<TagEntity?>(null) }

    Scaffold(topBar = { BackTopBar("标签管理", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (adding) {
                NameEditor(
                    title = "新标签",
                    initial = "",
                    onConfirm = vm::add,
                    onDismiss = { adding = false },
                )
            }
            renaming?.let { tag ->
                NameEditor(
                    title = "改名：${tag.name}",
                    initial = tag.name,
                    onConfirm = { text, done -> vm.rename(tag.id, text, done) },
                    onDismiss = { renaming = null },
                )
            }
            if (state.loaded && state.tags.isEmpty()) {
                Text(
                    "还没有标签。可以在这里添加，记账时也能现场新建。",
                    Modifier.weight(1f).padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    if (state.tags.isNotEmpty()) {
                        ListCard {
                            state.tags.forEachIndexed { i, tag ->
                                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                                key(tag.id) {
                                    TagRow(
                                        tag,
                                        uses = state.uses[tag.id] ?: 0,
                                        onRename = { adding = false; renaming = tag },
                                        onDelete = { renaming = null; deleting = tag },
                                    )
                                }
                            }
                        }
                        Text(
                            "点一个标签可以改名、删除（删标签不删账）",
                            Modifier.padding(8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            BottomAddButton("添加标签") { renaming = null; adding = true }
        }
    }
    deleting?.let { tag ->
        ConfirmDeleteDialog(
            title = "删除标签“${tag.name}”？",
            body = "已记的账不会删除，只是不再带这个标签。",
            onConfirm = { vm.delete(tag.id) },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun TagRow(tag: TagEntity, uses: Int, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { menu = true }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(tag.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (uses == 0) "还没用过" else "用在 $uses 笔",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Filled.MoreVert, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("改名") }, onClick = { menu = false; onRename() })
            DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; onDelete() })
        }
    }
}
