package app.tally.ui.backup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tally.core.backup.BackupAge
import app.tally.core.backup.BackupFreshness
import java.time.ZoneId

/**
 * 首页、投资总览上要不要出备份提醒（PRD F21-6、F21-7）：和备份页那一行同一个判断（[BackupFreshness.describe] 的 warn）。
 * 还没读到上次备份时间时不出，免得先闪一下“还没备份过”。
 */
fun backupReminder(state: AppBackupState, nowMillis: Long, zone: ZoneId): BackupAge? {
    if (!state.lastBackupRead) return null
    return BackupFreshness.describe(state.lastBackupAt, nowMillis, zone).takeIf { it.warn }
}

/** 提醒卡的标题：从没备份过写“还没备份过”，其余写“已 N 天没备份”。 */
fun backupReminderTitle(age: BackupAge): String = age.days?.let { "已 $it 天没备份" } ?: "还没备份过"

/** 错误色的整卡，点一下进备份页；照首页“待确认 N 笔”卡的大小来。没有关闭按钮（方案 A）。 */
@Composable
fun BackupReminderCard(age: BackupAge, onClick: () -> Unit) {
    val onCard = MaterialTheme.colorScheme.onErrorContainer
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = onCard),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(backupReminderTitle(age), style = MaterialTheme.typography.titleMedium, color = onCard)
                Text("${age.hint ?: ""}　点这里去备份", style = MaterialTheme.typography.bodySmall, color = onCard)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = onCard)
        }
    }
}
