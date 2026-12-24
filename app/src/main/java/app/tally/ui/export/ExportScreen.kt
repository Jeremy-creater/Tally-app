package app.tally.ui.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.export.ExportPeriod
import app.tally.ui.files.FilePickers
import app.tally.ui.files.FileTaskViewModel
import app.tally.ui.manage.BackTopBar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private enum class Choice(val label: String) { THIS_MONTH("本月"), LAST_MONTH("上月"), ALL("全部"), CUSTOM("自定义") }

/**
 * 导出 CSV：选范围（本月 / 上月 / 全部 / 自定义起止日期），点按钮后用系统的“保存文件”界面选位置，
 * 写完显示导出了几条。只导出当前账本（页面最上面写着是哪本）。不需要存储权限：文件位置由用户在系统界面里选。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportScreen(
    tasks: FileTaskViewModel,
    pickers: FilePickers,
    today: LocalDate,
    onBack: () -> Unit,
    ledgerName: String,
) {
    var choice by rememberSaveable { mutableStateOf(Choice.THIS_MONTH) }
    var customFrom by rememberSaveable { mutableStateOf(today.withDayOfMonth(1)) }
    var customTo by rememberSaveable { mutableStateOf(today) }
    var picking by remember { mutableStateOf<Boolean?>(null) } // true = 选开始日期，false = 选结束日期
    val state by tasks.state.collectAsStateWithLifecycle()

    val period: ExportPeriod = when (choice) {
        Choice.THIS_MONTH -> ExportPeriod.ThisMonth
        Choice.LAST_MONTH -> ExportPeriod.LastMonth
        Choice.ALL -> ExportPeriod.All
        Choice.CUSTOM -> ExportPeriod.Custom(customFrom, customTo)
    }
    val dates = period.dates(today)
    val invalid = dates != null && dates.first.isAfter(dates.second)

    Scaffold(topBar = { BackTopBar("导出 CSV", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("当前账本：$ledgerName", style = MaterialTheme.typography.titleMedium)
            Text("导出范围", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice.entries.forEach { c ->
                    FilterChip(selected = choice == c, onClick = { choice = c; tasks.clear() }, label = { Text(c.label) })
                }
            }
            if (choice == Choice.CUSTOM) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picking = true }) { Text("开始 $customFrom") }
                    OutlinedButton(onClick = { picking = false }) { Text("结束 $customTo") }
                }
            }
            Text(if (dates == null) "全部账目" else "${dates.first} 至 ${dates.second}", style = MaterialTheme.typography.bodyLarge)
            Text("文件名：${period.fileName(today)}", style = MaterialTheme.typography.bodyMedium)
            if (invalid) {
                Text("开始日期不能晚于结束日期", color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = { pickers.saveCsv(period.fileName(today), dates) },
                enabled = !invalid && !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("选择保存位置并导出") }
            state.exportStatus?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            Text(
                "导出的文件可以用 Excel、Numbers 或 WPS 打开。金额是人民币元；外币账另列原币金额和当时的汇率。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    picking?.let { isFrom ->
        val initial = if (isFrom) customFrom else customTo
        val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        val d = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        if (isFrom) customFrom = d else customTo = d
                    }
                    picking = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("取消") } },
        ) { DatePicker(state = state) }
    }
}
