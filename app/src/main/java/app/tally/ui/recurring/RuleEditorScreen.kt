package app.tally.ui.recurring

import app.tally.core.category.CategoryBadges
import app.tally.ui.components.CategoryBadge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.tally.core.category.CategoryNode
import app.tally.core.category.CategoryRules
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.ui.Labels
import app.tally.ui.manage.BackTopBar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 新增或修改一条周期账。隐藏的分类不列出，改旧的时原来的分类保留。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun RuleEditorScreen(vm: RecurringViewModel, editor: RuleEditor, categories: List<CategoryNode>) {
    Scaffold(topBar = { BackTopBar(if (editor.id == null) "新增周期账" else "修改周期账", vm::closeEditor) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SingleChoiceSegmentedButtonRow {
                listOf(EntryType.EXPENSE to "支出", EntryType.INCOME to "收入").forEachIndexed { i, (type, label) ->
                    SegmentedButton(
                        selected = editor.type == type,
                        onClick = { vm.setType(type) },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
                    ) { Text(label) }
                }
            }
            OutlinedTextField(
                value = editor.amountText,
                onValueChange = vm::setAmount,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("金额（${Labels.currency(editor.currency)}）") },
                singleLine = true,
                isError = editor.amountError != null,
                supportingText = editor.amountError?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            CurrencyChip(editor.currency, vm::setCurrency)
            CategoryChips(editor, categories, vm)
            Label("多久记一次")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in Frequency.entries) {
                    FilterChip(selected = f == editor.frequency, onClick = { vm.setFrequency(f) }, label = { Text(Labels.frequency(f)) })
                }
            }
            StartChip(editor.start, vm::setStart)
            Text(
                "到日子自动记一笔。当月没有那一天（如 31 日）就记在月末。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = editor.note,
                onValueChange = vm::setNote,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注（可不填）") },
                singleLine = true,
            )
            editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = vm::save, modifier = Modifier.fillMaxWidth()) { Text("保存") }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CurrencyChip(currency: Currency, onPick: (Currency) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(onClick = { open = true }, label = { Text(Labels.currency(currency)) })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (c in Currency.entries) {
                DropdownMenuItem(text = { Text(Labels.currency(c)) }, onClick = { open = false; onPick(c) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryChips(editor: RuleEditor, categories: List<CategoryNode>, vm: RecurringViewModel) {
    val offered = CategoryRules.pickerList(categories, editor.type, editor.keptCategoryId)
    val current = categories.firstOrNull { it.id == editor.categoryId }
    val parentId = current?.let { it.parentId ?: it.id }
    Label("分类")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (p in offered.filter { it.parentId == null }) {
            FilterChip(
                selected = p.id == parentId,
                onClick = { vm.selectParent(p.id) },
                label = { Text(p.name) },
                leadingIcon = { CategoryBadge(p.icon, CategoryBadges.colorIndex(p.id), size = 22.dp) },
            )
        }
    }
    val children = offered.filter { it.parentId != null && it.parentId == parentId }
    if (children.isNotEmpty()) {
        Label("细分（可不选）")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in children) {
                FilterChip(
                    selected = c.id == editor.categoryId,
                    onClick = { vm.toggleChild(c.id) },
                    label = { Text(c.name) },
                    leadingIcon = { CategoryBadge(c.icon, CategoryBadges.colorIndex(c.parentId ?: c.id), size = 22.dp) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StartChip(start: LocalDate, onPick: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    AssistChip(onClick = { open = true }, label = { Text("首次日期 ${start.year}年${start.monthValue}月${start.dayOfMonth}日") })
    if (open) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = start.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    open = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } },
        ) { DatePicker(picker) }
    }
}
