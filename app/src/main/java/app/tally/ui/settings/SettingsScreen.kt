package app.tally.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.MoveToInbox
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.data.meta.Ledger

/** 设置页里能进的各个子页面。 */
enum class SettingsItem(val label: String, val icon: ImageVector) {
    RECURRING("周期账", Icons.Outlined.Autorenew),
    AUTO_RECORD("自动记账", Icons.Outlined.NotificationsActive),
    CATEGORIES("分类管理", Icons.Outlined.Category),
    TAGS("标签管理", Icons.AutoMirrored.Outlined.Label),
    RATES("汇率", Icons.Outlined.CurrencyExchange),
    GUIDE("记账说明", Icons.AutoMirrored.Outlined.MenuBook),
    EXPORT("导出 CSV", Icons.Outlined.FileUpload),
    BACKUP("备份与恢复", Icons.Outlined.SettingsBackupRestore),
}

private val groups = listOf(
    listOf(SettingsItem.RECURRING, SettingsItem.AUTO_RECORD),
    listOf(SettingsItem.CATEGORIES, SettingsItem.TAGS, SettingsItem.RATES, SettingsItem.GUIDE),
    listOf(SettingsItem.EXPORT, SettingsItem.BACKUP),
)

/** 设置页：分组的白色卡片；应用锁和“清空全部记录”直接放在页面里。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    wipeVm: WipeViewModel,
    session: Int,
    lockEnabled: Boolean,
    onLockChange: (Boolean) -> Unit,
    onOpen: (SettingsItem) -> Unit,
    bottomBar: @Composable () -> Unit,
    targetChoices: List<Ledger> = emptyList(),
    targetId: Long? = null,
    onTarget: (Long) -> Unit = {},
    ledgerName: String,
    /** 应用锁开关下面的一句提示（比如开着投资账本密码时关不掉）；null 不显示。 */
    lockNote: String? = null,
) {
    LaunchedEffect(session) { wipeVm.open(session) }
    val wipeState by wipeVm.state.collectAsStateWithLifecycle()

    Scaffold(topBar = { TopAppBar(title = { Text("设置") }) }, bottomBar = bottomBar) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (group in groups) {
                Card(Modifier.fillMaxWidth()) {
                    group.forEachIndexed { i, item ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 52.dp), thickness = 0.5.dp)
                        ItemRow(item, onClick = { onOpen(item) })
                    }
                    // 两本以上收支账本才需要选：自动记账和小部件记到哪本
                    if (SettingsItem.AUTO_RECORD in group && targetChoices.size > 1) {
                        HorizontalDivider(Modifier.padding(start = 52.dp), thickness = 0.5.dp)
                        TargetRow(targetChoices, targetId, onTarget)
                    }
                }
            }
            LockCard(lockEnabled, onLockChange, lockNote)
            // 清空在最下面
            WipeCard(wipeState, wipeVm, ledgerName, CASHBOOK_WIPE_TEXTS)
        }
    }
}

/** 设置页里的“自动记账和小部件记到”：右边写着现在记到的那本，点开从收支账本里选一本。 */
@Composable
private fun TargetRow(choices: List<Ledger>, targetId: Long?, onTarget: (Long) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val name = choices.firstOrNull { it.id == targetId }?.name
    Row(
        Modifier.fillMaxWidth().clickable { choosing = true }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.MoveToInbox, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(TARGET_LABEL, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (name != null) Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(TARGET_LABEL) },
            text = {
                Column(Modifier.selectableGroup()) {
                    for (ledger in choices) {
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(
                                    selected = ledger.id == targetId,
                                    role = Role.RadioButton,
                                    onClick = { choosing = false; onTarget(ledger.id) },
                                )
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = ledger.id == targetId, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(ledger.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("取消") } },
        )
    }
}

private const val TARGET_LABEL = "自动记账和小部件记到"

@Composable
private fun ItemRow(item: SettingsItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(item.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
    }
}

/** 应用锁卡片：收支账本和投资账本的设置页共用，开的是同一把锁。 */
@Composable
fun LockCard(enabled: Boolean, onChange: (Boolean) -> Unit, note: String? = null) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LockSection(enabled, onChange)
            note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** 应用锁开关：打开时去设密码；关掉直接关（能进设置说明已经解锁了）。 */
@Composable
private fun LockSection(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Text("应用锁", style = MaterialTheme.typography.titleMedium)
    Row(
        Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("启用应用锁", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = enabled, onCheckedChange = null)
    }
    Text(
        "打开后，每次进入 App、或离开超过 1 分钟再回来，都要输入 6 位密码或用指纹解锁。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "忘记密码只能清除应用数据，记录会丢失；请记好密码并定期备份。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}
