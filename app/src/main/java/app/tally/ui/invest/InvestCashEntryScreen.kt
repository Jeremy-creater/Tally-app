package app.tally.ui.invest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency

/** 记一笔资金页的标记，和里面的金额框、保存按钮、转入转出期初三个选项、币种选项。 */
const val INVEST_CASH_ENTRY_TAG = "investCashEntry"
const val INVEST_CASH_AMOUNT_TAG = "investCashAmount"
const val INVEST_CASH_SAVE_TAG = "investCashSave"
const val INVEST_CASH_KIND_TAG = "investCashKind"
const val INVEST_CASH_CURRENCY_TAG = "investCashCurrency"

/**
 * 记一笔资金（PRD F16-2，效果图 ④）：转入 / 转出 / 期初资金，币种，金额（系统键盘），时间，渠道、备注；
 * 保存前写明会让现金和净转入怎么变。[onDone] 保存、删除或点返回时调用；[onTrade] 点顶上的“买入…”回到记交易。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun InvestCashEntryScreen(
    vm: InvestCashEntryViewModel,
    session: Int,
    entryId: Long?,
    onDone: () -> Unit,
    onTrade: (() -> Unit)?,
) {
    LaunchedEffect(session) { vm.open(session, entryId) }
    val ui by vm.form.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done, ui.session) { if (ui.done && ui.session == session) onDone() }
    Scaffold(
        modifier = Modifier.testTag(INVEST_CASH_ENTRY_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                title = { Text(if (ui.editingId == null) "记一笔资金" else "修改资金记录") },
                actions = {
                    if (onTrade != null && ui.editingId == null) TextButton(onClick = onTrade) { Text("记交易") }
                    if (ui.editingId != null && ui.loaded) TextButton(onClick = vm::requestDelete, enabled = ui.canSave) { Text("删除") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((kind, label) in listOf(CashKind.IN to "转入", CashKind.OUT to "转出", CashKind.OPENING to "期初资金")) {
                    FilterChip(
                        selected = ui.kind == kind,
                        onClick = { vm.pickKind(kind) },
                        modifier = Modifier.testTag(INVEST_CASH_KIND_TAG),
                        label = { Text(label) },
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in InvestCurrency.entries) {
                    FilterChip(
                        selected = ui.currency == c,
                        onClick = { vm.pickCurrency(c) },
                        modifier = Modifier.testTag(INVEST_CASH_CURRENCY_TAG),
                        label = { Text(c.nameZh) },
                    )
                }
            }
            OutlinedTextField(
                value = ui.amount,
                onValueChange = vm::setAmount,
                modifier = Modifier.fillMaxWidth().testTag(INVEST_CASH_AMOUNT_TAG),
                label = { Text("金额（最多 8 位小数）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DateTimeChip(ui.timeText, vm::localDate, vm::localTime, vm::setDate, vm::setTime)
            }
            OutlinedTextField(
                value = ui.channel,
                onValueChange = vm::setChannel,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("渠道（可不填）") },
                singleLine = true,
            )
            OutlinedTextField(
                value = ui.note,
                onValueChange = vm::setNote,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注（可不填）") },
            )
            ui.effectLine?.let { Text("保存后：$it", style = MaterialTheme.typography.bodyMedium) }
            Text(
                when (ui.kind) {
                    CashKind.IN -> "转入：钱从银行等账本外进到这本账本里。用人民币直接换成外币的，到兑换页记，不用在这里再记转入。"
                    CashKind.OUT -> "转出：钱从这本账本里取走。现金不够时会变成负数，仍能保存。"
                    CashKind.OPENING -> "期初资金：把某一天的现金余额直接定为起点，算作本金。同一币种只认最新一条，更早的不再计入。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(onClick = vm::save, enabled = ui.canSave, modifier = Modifier.fillMaxWidth().testTag(INVEST_CASH_SAVE_TAG)) { Text("保存") }
        }
    }
    if (ui.confirmDelete) {
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            title = { Text("删除这条资金记录？") },
            text = { Text("删掉后现金余额和净转入会重新计算。") },
            confirmButton = { TextButton(onClick = vm::confirmDelete) { Text("删除") } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text("取消") } },
        )
    }
}
