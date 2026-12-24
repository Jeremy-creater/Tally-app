package app.tally.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.ui.Labels
import app.tally.ui.home.DayCard
import app.tally.ui.home.DayView
import app.tally.ui.home.SummaryCell
import app.tally.ui.manage.BackTopBar
import app.tally.ui.theme.AmountColors
import java.time.ZoneId

/** 备注搜索：边输边列出匹配的账（不限月份），点一条进修改页。 */
@Composable
fun SearchScreen(vm: SearchViewModel, zone: ZoneId, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.refresh() }
    val state by vm.state.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    // 还没输入时直接弹出键盘；改完账回来时不弹，免得挡住结果
    LaunchedEffect(Unit) { if (state.query.isEmpty()) focus.requestFocus() }

    Scaffold(topBar = { BackTopBar("搜索", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::setQuery,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
                label = { Text("备注关键字") },
                singleLine = true,
            )
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    state.query.isBlank() -> hint("输入备注里的关键字")
                    state.resultsFor == state.query && state.days.isEmpty() -> hint("没有找到匹配的记录")
                    else -> entryDays(state.days, zone, onOpen)
                }
            }
        }
    }
}

/** 按标签查看：选一个标签，看它所有时间的支出、收入合计和明细。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagViewScreen(vm: TagViewViewModel, zone: ZoneId, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.refresh() }
    val state by vm.state.collectAsStateWithLifecycle()

    Scaffold(topBar = { BackTopBar("按标签", onBack) }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!state.loaded) return@LazyColumn
            if (state.tags.isEmpty()) {
                hint("还没有标签。记账时可以现场新建。")
                return@LazyColumn
            }
            item(key = "tags") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (tag in state.tags) {
                        FilterChip(selected = tag.id == state.selectedId, onClick = { vm.select(tag.id) }, label = { Text(tag.name) })
                    }
                }
            }
            if (state.selectedId == null) {
                hint("选一个标签查看")
            } else {
                item(key = "totals") { TotalsCard(state.expenseCents, state.incomeCents) }
                if (state.days.isEmpty()) hint("这个标签下还没有记录") else entryDays(state.days, zone, onOpen)
            }
        }
    }
}

@Composable
private fun TotalsCard(expenseCents: Long, incomeCents: Long) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceAround) {
            SummaryCell("支出", expenseCents, MaterialTheme.colorScheme.onSecondaryContainer, Modifier.weight(1f))
            SummaryCell("收入", incomeCents, AmountColors.income, Modifier.weight(1f))
        }
    }
}

private fun LazyListScope.hint(text: String) {
    item(key = "hint") {
        Text(text, Modifier.fillMaxWidth().padding(vertical = 32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 和首页一样的按天明细；这里会跨年，日期带上年份。 */
private fun LazyListScope.entryDays(days: List<DayView>, zone: ZoneId, onOpen: (Long) -> Unit) {
    for (day in days) {
        item(key = "day-${day.date}") { DayCard(day, zone, onOpen, title = Labels.fullDay(day.date)) }
    }
}
