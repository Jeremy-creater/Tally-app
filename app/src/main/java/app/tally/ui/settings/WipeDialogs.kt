package app.tally.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.tally.core.wipe.WipeConfirmation

/** 第二步输入框的测试标记。 */
const val WIPE_INPUT_TAG = "wipe-confirm-input"

/** 清空区里按账本类型不同的话：删什么留什么（[summary]），第一步对话框里账本名和“无法恢复”之后的几句（[details]）。 */
class WipeTexts(val summary: String, val details: List<String>)

val CASHBOOK_WIPE_TEXTS = WipeTexts(
    summary = "删除全部记账记录；分类、标签、汇率和其他设置都保留。",
    details = listOf(
        "周期账和预算会保留。今天之前到期的、今天已经记过的周期账不会再补出来。",
        "自动记账里待确认的账和没认出的通知也会删除；商户记住的分类和信任会保留。",
    ),
)

val INVEST_WIPE_TEXTS = WipeTexts(
    summary = "删除交易、兑换记录、资金记录、现价和标的；组合、市场、参考汇率和其他设置都保留。",
    details = listOf(
        "交易记录、兑换记录、资金记录和现价都会删掉，标的也会删掉。",
        "组合、市场、参考汇率和其他设置保留。",
    ),
)

/** 设置页最下面的清空卡片：出现确认输入框时整张卡片滚进可见范围，免得按钮被底部导航挡住。 */
@Composable
fun WipeCard(state: WipeState, vm: WipeViewModel, ledgerName: String, texts: WipeTexts) {
    val inView = remember { BringIntoViewRequester() }
    LaunchedEffect(state.step, state.done) {
        if (state.step != WipeConfirmation.Idle || state.done) {
            withFrameNanos { }
            inView.bringIntoView()
        }
    }
    Card(Modifier.fillMaxWidth().bringIntoViewRequester(inView)) {
        Column(Modifier.padding(16.dp)) { WipeSection(state, vm, ledgerName, texts) }
    }
}

/**
 * 设置页底部的“清空全部记录”。第一步是对话框（提醒先备份，取消/继续）；
 * 第二步直接显示在设置页里（不放进对话框：对话框里的输入框在电脑上的界面测试里会卡住），
 * 要输入“清空”两个字，红色的“清空”按钮才能点。只删当前账本的记账记录（确认框里写着是哪本），分类、标签和设置都保留。
 */
@Composable
private fun WipeSection(state: WipeState, vm: WipeViewModel, ledgerName: String, texts: WipeTexts) {
    val danger = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.error,
        contentColor = MaterialTheme.colorScheme.onError,
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("清空记录", style = MaterialTheme.typography.titleMedium)
        Text(
            texts.summary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.step == WipeConfirmation.Idle) {
            Button(onClick = vm::start, colors = danger, modifier = Modifier.fillMaxWidth()) { Text("清空全部记录") }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "请在下面输入「清空」两个字，确认删除全部记录。",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    OutlinedTextField(
                        value = state.text,
                        onValueChange = vm::edit,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag(WIPE_INPUT_TAG),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = vm::cancel) { Text("取消") }
                        Button(onClick = vm::confirm, enabled = state.canConfirm, colors = danger) { Text("清空") }
                    }
                }
            }
        }
        if (state.done) Text("已清空", color = MaterialTheme.colorScheme.primary)
    }

    if (state.asking) {
        AlertDialog(
            onDismissRequest = vm::cancel,
            title = { Text("清空全部记录？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前账本：$ledgerName", style = MaterialTheme.typography.titleSmall)
                    Text("清空后无法恢复。建议先到「备份与恢复」备份一份。")
                    texts.details.forEach { Text(it) }
                }
            },
            confirmButton = { TextButton(onClick = vm::continueFirst) { Text("继续") } },
            dismissButton = { TextButton(onClick = vm::cancel) { Text("取消") } },
        )
    }
}
