package app.tally.ui.report

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tally.core.stats.Period
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 选自定义时间段：开始、结束两个按钮各开一个系统日期框。起止倒过来或超过 120 个月时“确定”点不了。
 * 日期框用 UTC 零点表示一天，这里只取日期，和手机时区无关。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomRangeDialog(
    initialStart: LocalDate,
    initialEnd: LocalDate,
    onConfirm: (LocalDate, LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    var start by rememberSaveable { mutableStateOf(initialStart) }
    var end by rememberSaveable { mutableStateOf(initialEnd) }
    var picking by rememberSaveable { mutableStateOf<Boolean?>(null) } // true = 选开始日期，false = 选结束日期

    val isStart = picking
    if (isStart == null) {
        val problem = when {
            end < start -> "开始日期不能晚于结束日期"
            !Period.Custom.isValid(start, end) -> "最长 ${Period.Custom.MAX_MONTHS} 个月"
            else -> null
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("选择时间段") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text("开始 ${ReportText.date(start)}") }
                    OutlinedButton(onClick = { picking = false }, modifier = Modifier.fillMaxWidth()) { Text("结束 ${ReportText.date(end)}") }
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { onConfirm(start, end) }, enabled = problem == null) { Text("确定") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        )
    } else {
        val initial = (if (isStart) start else end).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let {
                        val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        if (isStart) start = day else end = day
                    }
                    picking = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("取消") } },
        ) { DatePicker(state = picker) }
    }
}
