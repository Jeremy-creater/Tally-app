package app.tally.ui.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.tally.core.backup.AutoBackupRules
import app.tally.core.backup.BackupCrypto
import app.tally.core.backup.BackupFreshness
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.ui.files.BackupPickers
import app.tally.ui.manage.BackTopBar
import java.time.LocalDate
import java.time.ZoneId

/**
 * 备份与恢复：把全部账本写成一个文件（用系统“保存文件”界面选位置），或从这样的文件恢复（先确认）。
 * 收支账本和投资账本的设置页都能进来，范围都是整机。页面上直接说明：文件没有加密，拿到文件的人都能看到账目；应用锁密码不在文件里。
 * 恢复的确认框和结果提示画在整个 App 的最外层（见 TallyApp），不跟着这一页走。
 */
@Composable
fun BackupScreen(
    backup: AppBackupViewModel,
    pickers: BackupPickers,
    today: LocalDate,
    onBack: () -> Unit,
    ledgerName: String,
    nowMillis: Long,
    zone: ZoneId,
) {
    val state by backup.state.collectAsStateWithLifecycle()
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var passwordProblem by remember { mutableStateOf<String?>(null) }

    Scaffold(topBar = { BackTopBar("备份与恢复", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 当前账本和范围各占一行，不并进下面的说明
            Text("当前账本：$ledgerName", style = MaterialTheme.typography.titleMedium)
            Text("备份全部账本（收支和投资），不含应用锁", style = MaterialTheme.typography.bodyMedium)
            val age = BackupFreshness.describe(state.lastBackupAt, nowMillis, zone)
            val ageColor = if (age.warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            Text(age.text, color = ageColor, style = MaterialTheme.typography.titleMedium)
            age.hint?.let { Text(it, color = ageColor, style = MaterialTheme.typography.bodyMedium) }
            Text(
                "备份文件包含每本账本的账目、分类、标签、预算、周期账、汇率设置、商户设置和待确认的账，以及投资账本的组合、标的、交易、现价和兑换记录。" +
                    "文件默认未加密：拿到这个文件的人都能看到你的账目，请放在自己信得过的地方。想加密，在下面设一个备份密码。",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text("备份不包含应用锁密码、自动记账开关和没认出的通知；恢复后这台手机上的这几样不变。", style = MaterialTheme.typography.bodyMedium)
            Text(
                "备份密码（选填）：设了就用 AES-256 加密整个文件，恢复时要输入同一个密码。密码只在你脑子里：忘了，这个备份就永远打不开，我也找不回。" +
                    "不设就留空。旧版本的 Tally 读不了加密备份。",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; passwordProblem = null },
                label = { Text("备份密码（选填，至少 6 位）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = confirm,
                onValueChange = { confirm = it; passwordProblem = null },
                label = { Text("再输一次密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            passwordProblem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(
                onClick = {
                    val problem = if (password.isEmpty() && confirm.isEmpty()) null else BackupCrypto.passwordProblem(password, confirm)
                    passwordProblem = problem
                    if (problem == null) {
                        backup.setBackupPassword(password)
                        pickers.saveBackup(fileName(today))
                    }
                },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("备份到文件") }
            OutlinedButton(
                onClick = pickers.openBackup,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("从文件恢复") }
            state.backupStatus?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            HorizontalDivider()
            AutoBackupSection(state, pickers, nowMillis, zone)
        }
    }
}

/** 最下面的“自动备份”一块（F21-8～F21-12，效果图 auto-backup-0.18.html）：没开、开着、上次失败三种样子。 */
@Composable
private fun AutoBackupSection(state: AppBackupState, pickers: BackupPickers, nowMillis: Long, zone: ZoneId) {
    val auto = state.autoBackup
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val warning = "自动备份没有加密，拿到这个文件夹的人都能看到你的账目。"
    if (!auto.enabled) {
        Text("自动备份", style = MaterialTheme.typography.titleMedium)
        Text(
            "每天第一次打开 App 时，自动备份一份到你选的文件夹，只留最近 7 份。选一个会同步出手机的文件夹（网盘 App 的同步文件夹、SD 卡），手机丢了也找得回。",
            color = muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(warning, color = muted, style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = pickers.chooseFolder, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text("选择文件夹，开启自动备份")
        }
        return
    }
    Text("自动备份：已开启", style = MaterialTheme.typography.titleMedium)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text("文件夹：${state.autoFolderName.orEmpty()}", style = MaterialTheme.typography.titleSmall)
            Text("每天第一次打开 App 时备份，只留最近 7 份", color = muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    AutoBackupRules.statusLine(auto.lastAt, auto.error, nowMillis, zone)?.let { line ->
        val failed = line.startsWith("上次自动备份失败")
        Text(
            line,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    Text(warning, color = muted, style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = pickers.chooseFolder, enabled = !state.busy) { Text("换文件夹") }
        TextButton(onClick = pickers.turnOffAuto, enabled = !state.busy) { Text("关闭自动备份") }
    }
}

/** 默认文件名，如 tally-backup-2026-12-08.json。 */
fun fileName(today: LocalDate): String = "tally-backup-$today.json"
