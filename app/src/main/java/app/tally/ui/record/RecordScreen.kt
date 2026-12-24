package app.tally.ui.record

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.category.CategoryBadges
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.ui.Labels
import app.tally.ui.components.CategoryBadge
import app.tally.ui.components.CategoryName
import app.tally.ui.components.Keypad
import app.tally.ui.theme.tabular
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** 记一笔 / 修改一笔。打开就能直接输金额；上次用的分类已预选，所以“记一笔 → 输金额 → 保存”就够了。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordScreen(
    vm: RecordViewModel,
    session: Int,
    editId: Long?,
    zone: ZoneId,
    onDone: () -> Unit,
    presetCategoryId: Long? = null,
) {
    LaunchedEffect(session) { vm.open(session, editId, presetCategoryId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val mine = state.session == session
    LaunchedEffect(mine, state.finished) { if (mine && state.finished) onDone() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = {
                    if (mine && state.loaded) TypeSwitch(state.type, vm::setType)
                },
                actions = {
                    if (mine && state.editing) TextButton(onClick = vm::requestDelete) { Text("删除") }
                },
            )
        },
    ) { padding ->
        if (!mine || !state.loaded) {
            Box(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            AmountDisplay(state)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CategoryPicker(state, vm)
                FieldsRow(state, zone, vm)
                OutlinedTextField(
                    value = state.note,
                    onValueChange = vm::setNote,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("备注（可不填）") },
                    singleLine = true,
                )
            }
            Keypad(onKey = vm::press, onSave = vm::save, saveEnabled = state.canSave)
        }
    }

    if (mine && state.confirmingDelete) {
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            text = { Text("确定删除这笔记录？") },
            confirmButton = { TextButton(onClick = vm::confirmDelete) { Text("删除") } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TypeSwitch(type: EntryType, onType: (EntryType) -> Unit) {
    SingleChoiceSegmentedButtonRow {
        listOf(EntryType.EXPENSE to "支出", EntryType.INCOME to "收入").forEachIndexed { i, (t, label) ->
            SegmentedButton(
                selected = type == t,
                onClick = { onType(t) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
            ) { Text(label) }
        }
    }
}

@Composable
private fun AmountDisplay(state: RecordState) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalAlignment = Alignment.End) {
        val symbol = if (state.currency == Currency.CNY) "¥" else Labels.currency(state.currency) + " "
        Text(
            symbol + state.amountText.ifEmpty { "0" },
            style = MaterialTheme.typography.displayMedium.tabular(),
            textAlign = TextAlign.End,
            color = if (state.amountText.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        state.cnyPreview?.let {
            Text("折合人民币 $it", style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        state.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    }
}

/** 一级分类一块白底网格；选中一级后，它的二级分类在下面另起一块浅绿底（可不选）。 */
@Composable
private fun CategoryPicker(state: RecordState, vm: RecordViewModel) {
    val parentColor = state.selectedParentId?.let(CategoryBadges::colorIndex)
    CategoryGrid(state.parents, MaterialTheme.colorScheme.surfaceContainerLow, "record-parents") { p ->
        CategoryCell(p, CategoryBadges.colorIndex(p.id), 44.dp, selected = p.id == state.selectedParentId) { vm.selectParent(p.id) }
    }
    if (state.children.isNotEmpty() && parentColor != null) {
        CategoryGrid(state.children, MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f), "record-children") { c ->
            CategoryCell(c, parentColor, 38.dp, selected = c.id == state.categoryId) { vm.toggleChild(c.id) }
        }
    }
}

private const val COLUMNS = 5

@Composable
private fun CategoryGrid(options: List<CategoryOption>, color: Color, tag: String, cell: @Composable (CategoryOption) -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag(tag).background(color, RoundedCornerShape(18.dp)).padding(horizontal = 2.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (line in options.chunked(COLUMNS)) {
            Row(Modifier.fillMaxWidth()) {
                for (option in line) Box(Modifier.weight(1f)) { cell(option) }
                // 最后一行补空位，列和上面对齐
                repeat(COLUMNS - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 图标在上、名字在下；选中的圆标外面一圈绿。 */
@Composable
private fun CategoryCell(option: CategoryOption, colorIndex: Int, size: Dp, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).selectable(selected = selected, onClick = onClick).padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val ring = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
        Box(Modifier.size(size + 4.dp).border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
            CategoryBadge(option.icon, colorIndex, size = size)
        }
        CategoryName(
            option.name,
            MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else null,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FieldsRow(state: RecordState, zone: ZoneId, vm: RecordViewModel) {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    var pickCurrency by remember { mutableStateOf(false) }
    var pickTags by remember { mutableStateOf(false) }
    val at = Instant.ofEpochMilli(state.occurredAt).atZone(zone)

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val year = if (at.year == state.currentYear) "" else "${at.year}年"
        AssistChip(onClick = { pickDate = true }, label = { Text("$year${at.monthValue}月${at.dayOfMonth}日") })
        AssistChip(onClick = { pickTime = true }, label = { Text("%02d:%02d".format(at.hour, at.minute)) })
        Box {
            AssistChip(onClick = { pickCurrency = true }, label = { Text(Labels.currency(state.currency)) })
            DropdownMenu(expanded = pickCurrency, onDismissRequest = { pickCurrency = false }) {
                for (c in Currency.entries) {
                    DropdownMenuItem(text = { Text(Labels.currency(c)) }, onClick = { pickCurrency = false; vm.setCurrency(c) })
                }
            }
        }
        AssistChip(
            onClick = { pickTags = true },
            label = {
                Text(
                    state.selectedTags.joinToString("、").ifEmpty { "＋标签" },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
    }

    if (pickTags) TagDialog(state, vm, onClose = { pickTags = false })

    if (pickDate) {
        val initial = at.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { vm.setDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    pickDate = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("取消") } },
        ) { DatePicker(picker) }
    }
    if (pickTime) {
        val picker = rememberTimePickerState(initialHour = at.hour, initialMinute = at.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            text = { TimePicker(picker) },
            confirmButton = { TextButton(onClick = { vm.setTime(picker.hour, picker.minute); pickTime = false }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("取消") } },
        )
    }
}

/** 选标签：点一下就生效，“完成”和返回只是关掉。新建的直接选上，弹窗不关。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TagDialog(state: RecordState, vm: RecordViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("标签（可多选）", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in state.allTags) {
                    FilterChip(selected = t in state.selectedTags, onClick = { vm.toggleTag(t) }, label = { Text(t) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("新标签名") },
                    singleLine = true,
                )
                TextButton(onClick = { vm.createTag(name); name = "" }) { Text("添加") }
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) { Text("完成") }
        }
    }
}
