package app.tally.ui.report

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.ui.manage.BackTopBar

/**
 * 报表里点进来的一组记录：这段时间、这个类型，金额从大到小。点一条进修改页，改完回到这里。
 * [scroll] 由外面保管，改完一笔或解锁回来时停在原处。
 */
@Composable
fun ReportListScreen(vm: ReportViewModel, scroll: LazyListState, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val drill = state.drill ?: return
    val rows = state.drillRows

    Scaffold(topBar = { BackTopBar(ReportText.drillTitle(drill, state.categories, state.type), onBack) }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            state = scroll,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (state.report == null) return@LazyColumn
            item(key = "summary") {
                Text(
                    "${ReportText.period(state.period, state.today)} · ${rows.size}笔 · 合计 ${ReportText.money(rows.sumOf { it.cnyCents })}",
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (rows.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "没有记录了",
                        Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            items(rows, key = { it.id }) { row ->
                Card(Modifier.fillMaxWidth()) {
                    ReportRecordRow(row, state.today, "list-row") { onOpen(row.id) }
                }
            }
        }
    }
}
