package app.tally.ui.invest

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.tally.security.LedgerLockObserver
import app.tally.security.LedgerPinOutcome
import app.tally.security.PinAttempt
import app.tally.ui.lock.LedgerCurrentPinScreen
import app.tally.ui.lock.LedgerPinSetupScreen
import app.tally.ui.lock.setupMessage

/** 账本密码在设置页里打开的整页：设新密码、改密码（先输现在的、再设新的）、关密码（先输现在的）。 */
enum class LedgerPinPage { SETUP, CHANGE_CHECK, CHANGE_NEW, OFF_CHECK }

/**
 * 投资账本设置页“账本密码”一项的状态（F22-1、F22-5）。[on] 是这本开着密码没有（读出来之前是 null，这时不画这一项）；
 * [page] 是正在打开的整页（转屏后还在）。改密码时输对的“现在的密码”只记在内存里，重建后从输现在的密码重来。
 */
@Stable
class LedgerPinSettingsState(private val pageState: MutableState<String?>) {
    var on by mutableStateOf<Boolean?>(null)
    var version by mutableIntStateOf(0)
    var current = ""

    var page: LedgerPinPage?
        get() = pageState.value?.let(LedgerPinPage::valueOf)
        set(value) {
            pageState.value = value?.name
        }

    /** 关掉整页，重新读一次开没开。 */
    fun close() {
        current = ""
        page = null
        version++
    }
}

@Composable
fun rememberLedgerPinSettings(ledgerId: Long, lock: LedgerLockObserver): LedgerPinSettingsState {
    val pageState = rememberSaveable(ledgerId) { mutableStateOf<String?>(null) }
    val state = remember(ledgerId) { LedgerPinSettingsState(pageState) }
    LaunchedEffect(ledgerId, state.version) { state.on = lock.isEnabled(ledgerId) }
    return state
}

/**
 * 设置页里的“账本密码”卡片（效果图 ①③）。关着时：开关、“进这本账本要另外输密码”、说明它不加密；应用锁没开时开关点不了，
 * 并提示先开应用锁。开着时：“已开启 · 每次进入都要输”和“改账本密码”。
 */
@Composable
fun LedgerPinCard(state: LedgerPinSettingsState, appLockOn: Boolean) {
    val on = state.on ?: return
    val canToggle = on || appLockOn
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(
                    value = on,
                    enabled = canToggle,
                    role = Role.Switch,
                    onValueChange = { state.page = if (on) LedgerPinPage.OFF_CHECK else LedgerPinPage.SETUP },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("账本密码", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (on) "已开启 · 每次进入都要输" else "进这本账本要另外输密码",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = on, onCheckedChange = null, enabled = canToggle)
            }
            if (on) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { state.page = LedgerPinPage.CHANGE_CHECK },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("改账本密码", style = MaterialTheme.typography.bodyLarge)
                        Text("先输当前密码", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("关掉开关也要先输一次当前密码。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "只是一道门，不加密：备份、自动备份和导出的表格里照样有这本的账目。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!on && !appLockOn) {
                Text("要先开应用锁才能开账本密码。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 账本密码的整页（效果图 ②，改和关先输现在的密码）。[page] 是要显示的那一页。 */
@Composable
fun LedgerPinPageHost(page: LedgerPinPage, state: LedgerPinSettingsState, ledgerId: Long, ledgerName: String, lock: LedgerLockObserver) {
    when (page) {
        LedgerPinPage.SETUP -> LedgerPinSetupScreen(
            ledgerName = ledgerName,
            submit = { pin, confirm ->
                val outcome = try {
                    lock.enable(ledgerId, pin, confirm)
                } catch (e: IllegalStateException) {
                    // 这本已经开着密码（比如别处刚开了）：回设置页，按库里的样子显示
                    LedgerPinOutcome.Done
                }
                when (outcome) {
                    LedgerPinOutcome.Done -> { state.close(); null }
                    is LedgerPinOutcome.Rejected -> setupMessage(outcome.reason)
                    is LedgerPinOutcome.BadPin -> { state.close(); null }
                }
            },
            onCancel = state::close,
        )
        LedgerPinPage.OFF_CHECK -> LedgerCurrentPinScreen(
            ledgerName = ledgerName,
            attempt = { pin ->
                when (val outcome = lock.disable(ledgerId, pin)) {
                    LedgerPinOutcome.Done -> PinAttempt.Accepted
                    is LedgerPinOutcome.BadPin -> outcome.attempt
                    is LedgerPinOutcome.Rejected -> PinAttempt.Wrong
                }
            },
            pinWait = lock::pinWait,
            onAccepted = { state.close() },
            onCancel = state::close,
        )
        LedgerPinPage.CHANGE_CHECK -> LedgerCurrentPinScreen(
            ledgerName = ledgerName,
            attempt = { pin -> lock.checkPin(ledgerId, pin) },
            pinWait = lock::pinWait,
            onAccepted = { pin -> state.current = pin; state.page = LedgerPinPage.CHANGE_NEW },
            onCancel = state::close,
        )
        LedgerPinPage.CHANGE_NEW -> {
            // 重建后内存里没有现在的密码了：从输现在的密码重来
            if (state.current.isEmpty()) {
                LaunchedEffect(Unit) { state.page = LedgerPinPage.CHANGE_CHECK }
                return
            }
            LedgerPinSetupScreen(
                ledgerName = ledgerName,
                submit = { pin, confirm ->
                    when (val outcome = lock.change(ledgerId, state.current, pin, confirm)) {
                        LedgerPinOutcome.Done -> { state.close(); null }
                        is LedgerPinOutcome.Rejected -> setupMessage(outcome.reason)
                        // 现在的密码这会儿不认了（比如刚好在等待）：回到输现在的密码那一步
                        is LedgerPinOutcome.BadPin -> { state.current = ""; state.page = LedgerPinPage.CHANGE_CHECK; null }
                    }
                },
                onCancel = state::close,
            )
        }
    }
}
