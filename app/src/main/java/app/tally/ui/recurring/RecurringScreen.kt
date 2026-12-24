package app.tally.ui.recurring

import androidx.compose.foundation.layout.width
import app.tally.ui.manage.ListCard
import app.tally.ui.manage.BottomAddButton
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.key
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import app.tally.ui.components.CategoryBadge
import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import app.tally.core.stats.MonthlyFixedExpense
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountFormatter
import app.tally.core.money.Currency
import app.tally.core.recurring.RuleStatus
import app.tally.recurring.NotificationPermission
import app.tally.ui.Labels
import app.tally.ui.manage.BackTopBar
import app.tally.ui.theme.AmountColors
import app.tally.ui.theme.tabular

/** 周期账：列表，和同一页里的新增/修改。保存第一条时申请通知权限。 */
@Composable
fun RecurringScreen(vm: RecurringViewModel, session: Int, onBack: () -> Unit) {
    LaunchedEffect(session) { vm.open(session) }
    val state by vm.state.collectAsStateWithLifecycle()
    val mine = state.session == session
    val editor = state.editor.takeIf { mine }

    val context = LocalContext.current
    var notificationsOn by remember { mutableStateOf(notificationsOn(context)) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn = notificationsOn(context)
    }
    LaunchedEffect(state.firstRuleSaved) {
        if (state.firstRuleSaved) {
            NotificationPermission.toRequest(context, firstRule = true)?.let(askPermission::launch)
            vm.notificationAsked()
        }
    }
    val enableNotifications = rememberEnableNotifications { notificationsOn = notificationsOn(context) }
    // 从系统设置改完通知开关、或后台补记过之后回来时更新
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsOn = notificationsOn(context)
        vm.refresh()
    }
    // 系统返回键：编辑中先回列表
    BackHandler(enabled = editor != null, onBack = vm::closeEditor)

    if (editor != null) {
        RuleEditorScreen(vm, editor, state.categories)
    } else {
        Scaffold(topBar = { BackTopBar("周期账", onBack) }) { padding ->
            if (!mine || !state.loaded) {
                Box(Modifier.fillMaxSize().padding(padding))
                return@Scaffold
            }
            Column(Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (state.rows.isEmpty()) {
                    Text(
                        "还没有周期账。房贷、车贷、会员订阅这类固定的账，建好后到日子自动记一笔。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (!notificationsOn) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "通知没开：到日子照常记账，只是不会提醒。",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = enableNotifications) { Text("开启通知") }
                    }
                }
                state.fixed?.let { FixedExpenseCard(it) }
                val (paused, coming) = state.rows.partition { it.paused }
                // 快到期的在前；以后不会再记的排最后
                RuleGroup("即将记账", coming.sortedWith(compareBy(nullsLast()) { it.status.next }), vm)
                RuleGroup("已暂停", paused, vm)
                if (state.rows.isNotEmpty()) {
                    Text(
                        "点一条：修改、暂停、删除",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            BottomAddButton("新增周期账", vm::add)
            }
        }
    }

    if (mine) state.confirm?.let { ConfirmDialog(it, vm) }
}

/** 最上面的合计卡：每月固定支出（PRD F8-6）。 */
@Composable
private fun FixedExpenseCard(fixed: MonthlyFixedExpense) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("每月固定支出", style = MaterialTheme.typography.bodySmall)
            Text(AmountFormatter.formatGrouped(fixed.totalCnyCents), style = MaterialTheme.typography.headlineMedium.tabular())
            val paused = if (fixed.pausedCount > 0) " · ${fixed.pausedCount} 条已暂停" else ""
            Text("${fixed.activeCount} 条在记$paused", style = MaterialTheme.typography.bodySmall)
            if (fixed.excludedCount > 0) {
                Text("其中 ${fixed.excludedCount} 条缺汇率或折合不到 0.01 元，没算进来", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun RuleGroup(title: String, rows: List<RuleRow>, vm: RecurringViewModel) {
    if (rows.isEmpty()) return
    Text(title, style = MaterialTheme.typography.titleSmall)
    ListCard {
        rows.forEachIndexed { i, row ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            key(row.id) { RuleLine(row, vm) }
        }
    }
}

/** 一条周期账；点一下弹出修改、暂停或恢复、删除。 */
@Composable
private fun RuleLine(row: RuleRow, vm: RecurringViewModel) {
    var menu by remember { mutableStateOf(false) }
    Box {
        // 整行可点，里面的文字合成一个节点，读屏时连着读
        Row(
            Modifier.fillMaxWidth().testTag("rule-row").clickable { menu = true }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CategoryBadge(row.icon, row.colorIndex, size = 36.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(row.categoryLabel, style = MaterialTheme.typography.titleMedium)
                val next = when {
                    row.paused -> "已暂停"
                    else -> row.status.next?.let { "下次 ${Labels.fullDay(it)}" } ?: "不会再记"
                }
                Text(
                    "${Labels.frequency(row.frequency)} · $next",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (row.note.isNotBlank()) {
                    Text(row.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                blockedReason(row.status)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.width(8.dp))
            val income = row.type == EntryType.INCOME
            val currency = if (row.currency == Currency.CNY) "" else Labels.currency(row.currency) + " "
            Text(
                (if (income) "+" else "-") + currency + AmountFormatter.formatGrouped(row.originalCents),
                style = MaterialTheme.typography.titleMedium.tabular(),
                color = if (income) AmountColors.income else AmountColors.expense,
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            fun item(label: String, onClick: () -> Unit): @Composable () -> Unit = {
                DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onClick() })
            }
            item("修改") { vm.edit(row.id) }()
            if (row.paused) item("恢复") { vm.resume(row.id) }() else item("暂停") { vm.pause(row.id) }()
            item("删除") { vm.askDelete(row.id) }()
        }
    }
}

/** 到日子记不了的原因；能记就是 null。 */
private fun blockedReason(status: RuleStatus): String? = when {
    status.missingRate && status.waiting > 0 -> "缺汇率：有 ${status.waiting} 期等着记，到“设置”里填了汇率就补上"
    status.missingRate -> "缺汇率：到“设置”里填汇率，否则到日子记不了"
    status.tooSmall && status.waiting > 0 -> "折合不到 0.01 元记不了：有 ${status.waiting} 期等着记，改大金额或到“设置”里改汇率就补上"
    status.tooSmall -> "折合不到 0.01 元：到日子记不了，请改大金额或到“设置”里改汇率"
    else -> null
}

@Composable
private fun ConfirmDialog(confirm: RecurringConfirm, vm: RecurringViewModel) {
    when (confirm) {
        is RecurringConfirm.Delete -> AlertDialog(
            onDismissRequest = vm::cancelConfirm,
            title = { Text("删除周期账") },
            text = { Text("删除后不再自动记。已经记下的账保留。") },
            confirmButton = { TextButton(onClick = vm::confirm) { Text("删除") } },
            dismissButton = { TextButton(onClick = vm::cancelConfirm) { Text("取消") } },
        )
        is RecurringConfirm.DropOnPause -> WaitingDialog(
            periods = confirm.periods,
            tooSmall = confirm.tooSmall,
            effect = "现在暂停，这 ${confirm.periods} 期会丢掉，以后不再补。" + keepHint(confirm.tooSmall),
            button = "仍然暂停",
            vm = vm,
        )
        is RecurringConfirm.WaitingOnSave -> WaitingDialog(
            periods = confirm.dropped + confirm.rewritten,
            tooSmall = confirm.tooSmall,
            effect = saveEffect(confirm),
            button = "仍然保存",
            vm = vm,
        )
    }
}

private fun saveEffect(confirm: RecurringConfirm.WaitingOnSave): String {
    if (confirm.dropped == 0) return "现在保存，这 ${confirm.rewritten} 期会按新内容补记。"
    val dropped = "改了周期或首次日期再保存，这 ${confirm.dropped} 期会丢掉，以后不再补。"
    return if (confirm.rewritten > 0) {
        dropped + "另外 ${confirm.rewritten} 期会按新内容补记。"
    } else {
        dropped + keepHint(confirm.tooSmall)
    }
}

private fun keepHint(tooSmall: Boolean): String =
    if (tooSmall) "想保留就先取消，改大金额或到“设置”里改汇率。" else "想保留就先取消，到“设置”里填汇率。"

@Composable
private fun WaitingDialog(periods: Int, tooSmall: Boolean, effect: String, button: String, vm: RecurringViewModel) {
    val reason = if (tooSmall) "折合不到 0.01 元" else "缺汇率"
    AlertDialog(
        onDismissRequest = vm::cancelConfirm,
        title = { Text("有 $periods 期还没记上") },
        text = { Text("这条周期账$reason，有 $periods 期等着记。$effect") },
        confirmButton = { TextButton(onClick = vm::confirm) { Text(button) } },
        dismissButton = { TextButton(onClick = vm::cancelConfirm) { Text("取消") } },
    )
}

/**
 * “开启通知”按钮：没有权限就申请；系统不再弹框（以前拒绝过两次）或权限有了但通知被关掉时，打开系统里本应用的通知设置。
 * 刚在弹框里点了拒绝的，不再跳设置。
 */
@Composable
private fun rememberEnableNotifications(onResult: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun rationale() = activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
    var rationaleBefore by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // 弹过框的拒绝，前后至少有一次“需要解释”为真；两次都为假说明系统没弹
        if (!granted && !rationaleBefore && !rationale()) openNotificationSettings(context)
        onResult()
    }
    return {
        if (NotificationPermission.granted(context)) {
            openNotificationSettings(context)
        } else {
            rationaleBefore = rationale()
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

private fun openNotificationSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )
}

private fun notificationsOn(context: Context): Boolean =
    NotificationPermission.granted(context) && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
