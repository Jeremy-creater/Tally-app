package app.tally.ui.auto

import app.tally.ui.components.CategoryBadge
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.clickable
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.R
import app.tally.core.notify.NotificationAccess
import app.tally.data.UnrecognizedNotification
import app.tally.notify.ListenerAccess
import app.tally.notify.PaymentScreenService
import app.tally.ui.Labels
import app.tally.ui.manage.BackTopBar
import app.tally.ui.manage.ListCard
import java.time.Instant
import java.time.ZoneId

/** “没认出”卡片上显示的应用名。通知只来自微信、支付宝，付款页面还可能来自其他几个。 */
private val APP_NAMES = mapOf(
    "com.tencent.mm" to "微信",
    "com.eg.android.AlipayGphone" to "支付宝",
    "com.taobao.taobao" to "淘宝",
    "com.jingdong.app.mall" to "京东",
    "com.sankuai.meituan" to "美团",
    "com.sankuai.meituan.takeoutnew" to "美团外卖",
    "com.xunmeng.pinduoduo" to "拼多多",
    "com.ss.android.ugc.aweme" to "抖音",
    "com.unionpay" to "云闪付",
    "com.vivo.wallet" to "vivo 钱包",
)

/** 系统“无障碍”里有没有打开本应用的读屏服务。 */
private fun isScreenAccessGranted(context: Context): Boolean {
    val own = ComponentName(context, PaymentScreenService::class.java)
    val setting = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    return NotificationAccess.isGranted(setting, own.packageName, own.className)
}

/** 自动记账：记到哪本（[targetName]）、通知和读取付款页面两个开关及授权、手机后台设置、信任的商户、没认出的内容。 */
@Composable
fun AutoRecordScreen(vm: AutoRecordViewModel, session: Int, zone: ZoneId, onBack: () -> Unit, targetName: String? = null) {
    LaunchedEffect(session) { vm.open(session) }
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ListenerAccess.isGranted(context)) }
    var screenGranted by remember { mutableStateOf(isScreenAccessGranted(context)) }
    // 从系统设置页回来时重新看有没有给权限
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = ListenerAccess.isGranted(context)
        screenGranted = isScreenAccessGranted(context)
        vm.refresh()
    }
    val state by vm.state.collectAsStateWithLifecycle()

    Scaffold(topBar = { BackTopBar("自动记账", onBack) }) { padding ->
        if (state.session != session || !state.loaded) {
            Box(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SwitchCard(state.enabled, granted, targetName, vm::setEnabled)
            ScreenCard(state.screenEnabled, screenGranted, vm::setScreenEnabled)
            PhoneGuide()
            TrustedSection(state.trusted, vm::setCategory, vm::cancelTrust)
            UnrecognizedSection(state, zone, vm)
        }
    }
}

/** 最上面的绿色卡片：开关、记到哪本、通知使用权。 */
@Composable
private fun SwitchCard(enabled: Boolean, granted: Boolean, targetName: String?, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val appName = context.getString(R.string.app_name)
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onChange),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("开启自动记账", Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
                Switch(checked = enabled, onCheckedChange = null)
            }
            // 开关管的是这本账本：通知记到这里
            if (targetName != null) Text("记到：$targetName", style = MaterialTheme.typography.bodyLarge)
            Text(
                (if (granted) "通知使用权：已开" else "通知使用权：还没开") +
                    "。只看微信、支付宝的支付通知，其他通知看过就丢，聊天内容不保存。全部在手机里处理，不联网。",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!enabled) {
                Text(
                    "打开后，认出的付款和收款先放进“待确认”（首页最上面），你确认了才记账。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (enabled && !granted) {
                Text(
                    "还差一步：现在什么通知都收不到。点下面的按钮，在系统列表里找到“$appName”并打开，再返回这里。" +
                        "如果开不了，点开下面的“手机设置指引”看第 1 条。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (!granted) {
                SettingsButton("去开启通知使用权") { Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
            }
        }
    }
}

/** 读取付款页面的开关、无障碍授权、读什么留什么；开着时再说明怎么让它不被系统关掉。 */
@Composable
private fun ScreenCard(enabled: Boolean, granted: Boolean, onChange: (Boolean) -> Unit) {
    val appName = LocalContext.current.getString(R.string.app_name)
    ListCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onChange),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("读取付款页面（扫码付款用）", Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                Switch(checked = enabled, onCheckedChange = null)
            }
            Hint("扫码付款常常没有通知。打开后，Tally 从付款成功页和账单详情页上认出这笔钱。")
            Hint("只读这些应用：微信、支付宝、淘宝、京东、美团、美团外卖、拼多多、抖音、云闪付、vivo 钱包。")
            Hint(
                "认出的账只留下金额、收支、商户和时间，页面上其他文字看过就丢。" +
                    "认不出的付款成功页，会把成功字样和带金额的行存在下面“没认出”里，直到你删掉" +
                    "（超过 20 条时最早的会被挤掉）。全部在手机里处理，不联网。",
            )
            if (enabled) {
                if (!granted) {
                    Text(
                        "读屏还没授权，现在什么页面都读不到。点下面的按钮，在“无障碍”里找到“$appName 读屏记账”并打开，再返回这里。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    SettingsButton("去开启无障碍授权") { Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
                }
                Step(
                    "无障碍里开不了时",
                    "打开手机设置里本应用的“应用信息”，点右上角菜单，选“允许受限制的设置”，再回来开。",
                )
                Step(
                    "别让系统把它关掉",
                    "iQOO / OriginOS 会清理后台：在最近任务里给本应用上锁，允许自启动和后台耗电。" +
                        "以后发现扫码付款不记了，回这里看看授权还在不在。",
                )
            }
        }
    }
}

@Composable
private fun PhoneGuide() {
    var open by rememberSaveable { mutableStateOf(false) }
    ListCard {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("手机设置指引", style = MaterialTheme.typography.titleMedium)
                Hint("4 步，保证后台能收到通知")
            }
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GuideSteps()
            }
        }
    }
}

@Composable
private fun GuideSteps() {
    Hint("iQOO / OriginOS。系统各版本里的名字和位置可能略有不同。")
    Step(
        "1. 通知使用权开不了时",
        "手动安装的应用，系统可能把开关变灰或提示“受限设置”。打开本应用的系统页面（应用信息），" +
            "点右上角的菜单，选“允许受限设置”，再回来开通知使用权。",
    )
    Step("2. 允许自启动", "在系统设置里找到“自启动”（常在“应用与权限”的权限管理里），把本应用打开。")
    SettingsButton("打开本应用的系统页面") { context ->
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }
    Step(
        "3. 电量不受限制",
        "在系统设置的“电池”里找到本应用的后台耗电管理，选“不受限制”或“允许后台高耗电”，免得后台被关掉。",
    )
    SettingsButton("打开电池优化设置") { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
    Step(
        "4. 让微信和支付宝显示通知详情",
        "系统设置里允许微信、支付宝发通知；微信和支付宝自己的通知设置里打开“显示通知详情”。" +
            "通知里不写金额，就认不出来。",
    )
}

@Composable
private fun Step(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}

/** 打开一个系统自带的设置页；打不开时在按钮下面说一声，不能闪退。 */
@Composable
private fun SettingsButton(label: String, intent: (Context) -> Intent) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    OutlinedButton(onClick = {
        failed = try {
            context.startActivity(intent(context))
            false
        } catch (e: ActivityNotFoundException) {
            true
        } catch (e: SecurityException) {
            true
        }
    }) { Text(label) }
    if (failed) {
        Text(
            "打不开这个系统页面。请自己到手机的“设置”里找上面说的那一项。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun TrustedSection(
    merchants: List<TrustedMerchant>,
    onPick: (String, Long) -> Unit,
    onCancel: (String) -> Unit,
) {
    Text("信任的商户（直接记账）", style = MaterialTheme.typography.titleSmall)
    if (merchants.isEmpty()) {
        Hint("还没有。确认一笔支出时勾上“信任此商户，以后直接入账”，就会出现在这里。")
        return
    }
    ListCard {
        merchants.forEachIndexed { i, merchant ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            key(merchant.name) {
                MerchantRow(merchant, { onPick(merchant.name, it) }, { onCancel(merchant.name) })
            }
        }
    }
}

/** 一个信任的商户；点一下换支出分类或取消信任。 */
@Composable
private fun MerchantRow(merchant: TrustedMerchant, onPick: (Long) -> Unit, onCancel: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.testTag("trusted-${merchant.name}")) {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(merchant.name, style = MaterialTheme.typography.bodyLarge)
                Hint("记到：${merchant.categoryLabel}")
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("取消信任") }, onClick = { open = false; onCancel() })
            HorizontalDivider()
            for (choice in merchant.choices) {
                DropdownMenuItem(
                    text = { Text(choice.label) },
                    leadingIcon = { CategoryBadge(choice.icon, choice.colorIndex, size = 28.dp) },
                    onClick = { open = false; onPick(choice.id) },
                )
            }
        }
    }
}

@Composable
private fun UnrecognizedSection(state: AutoRecordState, zone: ZoneId, vm: AutoRecordViewModel) {
    val context = LocalContext.current
    Text("没认出的通知（最多 20 条）", style = MaterialTheme.typography.titleSmall)
    Hint(
        "带金额但认不出的支付通知原文，或付款成功页上的几行字。可以复制下来，用来补充识别规则；" +
            "发给别人之前，建议先把里面的名字和金额改成假的。",
    )
    if (state.unrecognized.isEmpty()) Hint("现在没有。")
    for (item in state.unrecognized) {
        UnrecognizedCard(
            item,
            zone,
            copied = state.copiedId == item.id,
            onCopy = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("通知原文", "${item.title}\n${item.text}"))
                vm.copied(item.id)
            },
            onDelete = { vm.delete(item.id) },
        )
    }
}

@Composable
private fun UnrecognizedCard(
    item: UnrecognizedNotification,
    zone: ZoneId,
    copied: Boolean,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val at = Instant.ofEpochMilli(item.postedAt).atZone(zone)
    val app = APP_NAMES[item.source] ?: item.source
    ListCard(Modifier.testTag("unrecognized-${item.id}")) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            Hint("$app · ${item.title} · ${Labels.day(at.toLocalDate())} ${"%02d:%02d".format(at.hour, at.minute)}")
            Text(item.text, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (copied) Hint("已复制")
                TextButton(onClick = onCopy) { Text("复制") }
                TextButton(onClick = onDelete) { Text("删除") }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
