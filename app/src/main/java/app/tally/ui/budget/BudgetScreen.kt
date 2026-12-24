package app.tally.ui.budget

import app.tally.core.category.CategoryBadges
import app.tally.ui.components.CategoryBadge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** “预算”页签：每月总预算，加上各支出一级分类的预算。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetScreen(vm: BudgetViewModel, session: Int, bottomBar: @Composable () -> Unit) {
    LaunchedEffect(session) { vm.open(session) }
    val state by vm.state.collectAsStateWithLifecycle()
    val mine = state.session == session

    Scaffold(topBar = { TopAppBar(title = { Text("预算") }) }, bottomBar = bottomBar) { padding ->
        if (!mine || !state.loaded) {
            Box(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }
        Column(
            // 键盘弹出时可滚动区域缩到键盘上沿（底栏的高度已经算过，不重复留白），保存按钮滚得出来
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "设一次每个月都有效，单位是元。留空就是不设。分类预算包含它的二级分类。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.fields.forEach { field ->
                if (field == state.fields.getOrNull(1)) Text("分类预算", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = field.text,
                    onValueChange = { vm.edit(field.categoryId, it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(field.label) },
                    leadingIcon = field.categoryId?.let { id ->
                        { CategoryBadge(field.icon.orEmpty(), CategoryBadges.colorIndex(id), size = 28.dp) }
                    },
                    singleLine = true,
                    isError = field.error != null,
                    supportingText = field.error?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
            if (state.saved) {
                Text("已保存", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Button(onClick = vm::save, modifier = Modifier.fillMaxWidth()) { Text("保存") }
        }
    }
}
