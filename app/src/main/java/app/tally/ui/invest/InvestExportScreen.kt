package app.tally.ui.invest

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tally.data.invest.InvestExportRepository
import app.tally.ui.files.FileTaskState
import app.tally.ui.files.InvestPickers
import app.tally.ui.manage.BackTopBar
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 投资账本的三份导出（PRD F13-11）。[slug] 用在默认文件名里。 */
enum class InvestExportKind(val button: String, private val slug: String) {
    TRADES("导出交易记录", "trades"),
    EXCHANGES("导出兑换记录", "exchanges"),
    CASH("导出资金记录", "cash"),
    ;

    /** 默认文件名，如 tally-invest-trades-2026-12-08.csv。 */
    fun fileName(today: LocalDate): String = "tally-invest-$slug-$today.csv"
}

/** 当前投资账本的导出和它的结果。放在 ViewModel 里，锁屏盖住页面时进行中的操作和结果都不会丢。 */
class InvestExportViewModel(private val export: InvestExportRepository) : ViewModel() {
    private val _state = MutableStateFlow(FileTaskState())
    val state: StateFlow<FileTaskState> = _state.asStateFlow()

    /** 清掉上次的提示（重新进入页面、重新选文件时）。 */
    fun clear() = _state.update { FileTaskState(busy = it.busy) }

    fun export(uri: Uri, kind: InvestExportKind) {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val status = try {
                when (kind) {
                    InvestExportKind.TRADES -> "已导出 ${export.exportTrades(uri)} 笔交易"
                    InvestExportKind.EXCHANGES -> "已导出 ${export.exportExchanges(uri)} 条兑换记录"
                    InvestExportKind.CASH -> "已导出 ${export.exportCash(uri)} 条资金记录"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "导出失败：没能写入这个文件，请换个位置再试"
            }
            _state.update { it.copy(busy = false, exportStatus = status) }
        }
    }
}

/**
 * 投资账本的导出页（样子照收支账本的导出页）：交易记录、兑换记录、资金记录各一个按钮、各一个文件，都是当前账本的全部历史。
 */
@Composable
fun InvestExportScreen(
    tasks: InvestExportViewModel,
    pickers: InvestPickers,
    today: LocalDate,
    onBack: () -> Unit,
    ledgerName: String,
) {
    val state by tasks.state.collectAsStateWithLifecycle()
    Scaffold(topBar = { BackTopBar("导出 CSV", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("当前账本：$ledgerName", style = MaterialTheme.typography.titleMedium)
            Text("导出这本账本的全部历史，交易记录、兑换记录和资金记录各一个文件。", style = MaterialTheme.typography.bodyLarge)
            for (kind in InvestExportKind.entries) {
                Button(
                    onClick = { pickers.saveCsv(kind, kind.fileName(today)) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(kind.button) }
            }
            state.exportStatus?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            Text(
                "导出的文件可以用 Excel、Numbers 或 WPS 打开。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
