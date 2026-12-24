package app.tally.ui.backup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.tally.core.backup.AppBackup
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.BackupMessages
import app.tally.core.backup.BackupSnapshot
import java.time.ZoneId

/** 恢复前的确认框。 */
@Composable
fun RestoreConfirmDialog(pending: PendingRestore, zone: ZoneId, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val text = when (val d = pending.decoded) {
        is AppBackupDecodeResult.Full -> fullText(pending, d.backup, zone)
        is AppBackupDecodeResult.Legacy -> legacyText(pending, d.snapshot, zone)
        else -> return
    } + if (pending.clearsLedgerLocks) "\n\n$LEDGER_LOCKS_CLEARED" else ""
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("从备份恢复？") },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("恢复") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消") } },
    )
}

/** 恢复会清掉全部投资账本密码时，确认框最后加的一句（F22-7）。 */
private const val LEDGER_LOCKS_CLEARED = "恢复后要重新设投资账本密码"

private fun fullText(pending: PendingRestore, backup: AppBackup, zone: ZoneId): String {
    val entries = backup.ledgers.sumOf { it.cashbook?.entries?.size ?: 0 }
    val trades = backup.ledgers.sumOf { it.invest?.trades?.size ?: 0 }
    val exchanges = backup.ledgers.sumOf { it.invest?.exchanges?.size ?: 0 }
    val cash = backup.ledgers.sumOf { it.invest?.cash?.size ?: 0 }
    return "恢复会覆盖现有数据：手机里现在的全部账本都会删掉，换成备份里的账本" +
        "（账目、分类、标签、预算、周期账、汇率设置、商户设置、待确认的账和投资记录）。应用锁设置和自动记账开关不变。\n\n" +
        "将被删掉的账本：${pending.preview.removed.joinToString("、")}\n" +
        "备份里的账本：${pending.preview.incoming.joinToString("、")}\n" +
        "备份里有 $entries 笔账、$trades 笔投资交易、$exchanges 笔兑换、$cash 条资金记录。\n\n" +
        BackupMessages.createdAt(backup.createdAt, zone)
}

private fun legacyText(pending: PendingRestore, snapshot: BackupSnapshot, zone: ZoneId): String {
    val name = pending.preview.legacyTargetName.orEmpty()
    val count = "（备份里有 ${snapshot.entries.size} 笔账）"
    val what = if (pending.createsLedger) {
        "恢复会新建账本「$name」放这个备份里的内容$count，现有账本都不动。应用锁设置不变。"
    } else {
        "恢复会覆盖现有数据：账本「$name」里现在的账目、分类、标签、预算、周期账、汇率设置、商户设置和待确认的账都会换成这个备份里的内容" +
            "$count。其他账本不动。应用锁设置不变。"
    }
    val where = if (pending.hasOtherLedgers) "「$name」里" else "手机里"
    return what + "\n\n" +
        (if (snapshot.formatVersion < 2) "这是旧版 Tally 做的备份，恢复后${where}不会有任何预算和周期账。\n\n" else "") +
        (if (snapshot.formatVersion < 3) "这个备份里没有自动记账的数据，恢复后商户设置和待确认的账是空的。\n\n" else "") +
        BackupMessages.createdAt(snapshot.createdAt, zone)
}

/** 恢复完弹一次的结果。 */
@Composable
fun RestoreResultDialog(message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
    )
}

/** 恢复进行中盖在最上面的一层：吃掉全部点击，返回键不理。要放在页面内容的后面，返回键才轮得到它。 */
@Composable
fun RestoringLayer() {
    BackHandler {}
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(Modifier.padding(32.dp), shape = RoundedCornerShape(20.dp)) {
            Column(
                Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
                Text("正在恢复，请稍等，不要关掉 App", style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/**
 * 选的备份加了密码：输入密码再读。输错了留在框里提示。
 * 不用系统弹窗（AlertDialog）：输入框放进弹窗窗口，在这里的界面测试里会让界面一直不空闲；
 * 做成和 [RestoringLayer] 一样的覆盖层，吃掉点击，返回键等于取消。
 */
@Composable
fun BackupPasswordDialog(error: String?, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    var password by remember { mutableStateOf("") }
    BackHandler(onBack = onCancel)
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f))
            // 只吞掉没人处理的点击（背后的页面点不到），框里的按钮照常点
            .pointerInput(Unit) { detectTapGestures {} },
        contentAlignment = Alignment.Center,
    ) {
        Surface(Modifier.padding(24.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("输入备份密码", style = MaterialTheme.typography.titleLarge)
                Text("这个备份加了密码，输入做备份时设的密码才能读。")
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("备份密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel) { Text("取消") }
                    TextButton(onClick = { onSubmit(password); password = "" }, enabled = password.isNotEmpty()) { Text("确定") }
                }
            }
        }
    }
}
