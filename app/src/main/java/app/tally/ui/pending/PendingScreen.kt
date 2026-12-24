package app.tally.ui.pending

import app.tally.ui.components.CategoryBadge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountFormatter
import app.tally.ui.Labels
import app.tally.ui.manage.BackTopBar
import app.tally.ui.theme.AmountColors
import app.tally.ui.theme.tabular
import java.time.Instant
import java.time.ZoneId

/** 待确认：通知里认出来、还没记账的。确认了才算账。 */
@Composable
fun PendingScreen(vm: PendingViewModel, session: Int, zone: ZoneId, onBack: () -> Unit) {
    LaunchedEffect(session) { vm.open(session) }
    // 回到 App 时重新读：“可能已经记过”要看现在的账
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val state by vm.state.collectAsStateWithLifecycle()

    Scaffold(topBar = { BackTopBar("待确认", onBack) }) { padding ->
        if (state.session != session || !state.loaded) {
            Box(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.rows.isEmpty()) {
                item(key = "empty") { Text("没有待确认的记录", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(state.rows, key = { it.item.id }) { row -> PendingCard(row, zone, vm) }
        }
    }
}

@Composable
private fun PendingCard(row: PendingRow, zone: ZoneId, vm: PendingViewModel) {
    val item = row.item
    val id = item.id
    val income = item.type == EntryType.INCOME
    val at = Instant.ofEpochMilli(item.occurredAt).atZone(zone)
    val time = "%02d:%02d".format(at.hour, at.minute)

    Card(Modifier.fillMaxWidth().testTag("pending-$id")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.merchant.ifBlank { "没写商户" }, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${if (income) "收入" else "支出"} · ${Labels.day(at.toLocalDate())} $time",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "¥" + AmountFormatter.formatGrouped(item.cents),
                    style = MaterialTheme.typography.titleLarge.tabular(),
                    color = if (income) AmountColors.income else AmountColors.expense,
                )
            }
            if (item.possibleDuplicate) {
                Text(
                    "可能已经记过：前后 5 分钟内有一笔同样金额的账",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AmountColors.warning,
                )
            }
            OutlinedTextField(
                value = row.amountText,
                onValueChange = { vm.setAmount(id, it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("金额（元）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            CategoryMenu(row) { vm.setCategory(id, it) }
            OutlinedTextField(
                value = row.note,
                onValueChange = { vm.setNote(id, it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注") },
                singleLine = true,
            )
            if (item.canTrust) {
                Row(
                    Modifier.fillMaxWidth().toggleable(value = row.trust, role = Role.Checkbox, onValueChange = { vm.setTrust(id, it) }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = row.trust, onCheckedChange = null)
                    Text("信任此商户，以后直接入账", Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp))
                }
            }
            row.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { vm.ignore(id) }) { Text("忽略") }
                Button(onClick = { vm.confirm(id) }) { Text("确认记账") }
            }
        }
    }
}

@Composable
private fun CategoryMenu(row: PendingRow, onPick: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("分类：${row.categoryLabel ?: "请选择"}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (choice in row.choices) {
                DropdownMenuItem(
                    text = { Text(choice.label) },
                    leadingIcon = { CategoryBadge(choice.icon, choice.colorIndex, size = 28.dp) },
                    onClick = { open = false; onPick(choice.id) },
                )
            }
        }
    }
}
