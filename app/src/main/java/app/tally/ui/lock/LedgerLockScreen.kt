package app.tally.ui.lock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.tally.core.lock.LedgerPinSetupResult
import app.tally.core.lock.LockoutPolicy
import app.tally.core.lock.PinPolicy
import app.tally.security.LedgerPinOutcome
import app.tally.security.PinAttempt
import app.tally.security.PinWait
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 投资账本密码的锁页（F22-3、F22-4，效果图 ④⑤⑥）：锁图标、账本名、“输入这本账本的密码”、6 位密码键盘，
 * 没有指纹按钮（账本密码只认密码）。下面是“忘了密码”和“切到别的账本”（[canSwitch] 为假时不出）。
 * 输错显示“密码不对，还能再试 N 次就要等待”，要等待时显示“输错太多次，请 30 秒后再试”并停用键盘；次数每本账本各自计。
 * “忘了密码”：先输应用锁密码（计应用锁的次数），对了再给这本设新密码（输两次），账目不动；“取消”或返回键回到锁页。
 * 已输的几位只记在内存里：转屏等重建后清零重输，不会拿半截密码去试。
 */
@Composable
fun LedgerLockScreen(
    ledgerName: String,
    canSwitch: Boolean,
    unlock: suspend (String) -> PinAttempt,
    pinWait: suspend () -> PinWait,
    checkAppPin: suspend (String) -> PinAttempt,
    appPinWait: suspend () -> PinWait,
    reset: suspend (appPin: String, newPin: String, confirm: String) -> LedgerPinOutcome,
    onSwitch: () -> Unit,
) {
    var step by remember { mutableStateOf(Step.LOCK) }
    // 只在内存里留到设好新密码为止
    var appPin by remember { mutableStateOf("") }
    BackHandler(enabled = step != Step.LOCK) { appPin = ""; step = Step.LOCK }
    when (step) {
        Step.LOCK -> PinGate(
            icon = Icons.Filled.Lock,
            title = ledgerName,
            hint = "输入这本账本的密码",
            attempt = unlock,
            pinWait = pinWait,
            onAccepted = {},
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TextButton(onClick = { step = Step.APP_PIN }) { Text("忘了密码") }
                if (canSwitch) TextButton(onClick = onSwitch) { Text("切到别的账本") }
            }
        }
        Step.APP_PIN -> PinGate(
            icon = Icons.Filled.Key,
            title = "输入应用锁密码",
            hint = "输对后给“$ledgerName”设新密码，账目不动",
            attempt = checkAppPin,
            pinWait = appPinWait,
            onAccepted = { pin -> appPin = pin; step = Step.NEW_PIN },
        ) {
            TextButton(onClick = { step = Step.LOCK }) { Text("取消") }
        }
        Step.NEW_PIN -> LedgerPinSetupScreen(
            ledgerName = ledgerName,
            submit = { pin, confirm ->
                when (val outcome = reset(appPin, pin, confirm)) {
                    LedgerPinOutcome.Done -> { appPin = ""; null }
                    is LedgerPinOutcome.Rejected -> setupMessage(outcome.reason)
                    // 应用锁密码这会儿不认了（比如刚好在等待）：回到输应用锁密码那一步
                    is LedgerPinOutcome.BadPin -> { appPin = ""; step = Step.APP_PIN; null }
                }
            },
            onCancel = { appPin = ""; step = Step.LOCK },
        )
    }
}

private enum class Step { LOCK, APP_PIN, NEW_PIN }

/**
 * 改密码、关密码前先输这本账本现在的密码（F22-5，效果图 ③）：同锁页一样的键盘和“还能再试 N 次”“请 30 秒后再试”，
 * 次数算在这本账本上。[attempt] 返回 [PinAttempt.Accepted] 时调 [onAccepted]；“取消”或返回键调 [onCancel]，什么都不改。
 */
@Composable
fun LedgerCurrentPinScreen(
    ledgerName: String,
    attempt: suspend (String) -> PinAttempt,
    pinWait: suspend () -> PinWait,
    onAccepted: (String) -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    PinGate(
        icon = Icons.Filled.Lock,
        title = ledgerName,
        hint = "先输入这本账本现在的密码",
        attempt = attempt,
        pinWait = pinWait,
        onAccepted = onAccepted,
    ) {
        TextButton(onClick = onCancel) { Text("取消") }
    }
}

/** 设账本密码被拒时给用户看的话（效果图 ②）。 */
fun setupMessage(reason: LedgerPinSetupResult): String? = when (reason) {
    LedgerPinSetupResult.Ok -> null
    LedgerPinSetupResult.AppLockOff -> "要先开应用锁才能开账本密码"
    LedgerPinSetupResult.SameAsAppPin -> "不能和应用锁密码相同"
    LedgerPinSetupResult.Invalid, LedgerPinSetupResult.Mismatch -> MISMATCH
}

private const val MISMATCH = "两次输的不一样，请重新设置"

/**
 * 输 6 位密码的一页：输满自动试 [attempt]。打开时和每次试完读一次 [pinWait]：
 * 要等待时显示剩余时间（每隔不到 1 秒重读）并停用键盘；输错显示还能再试几次。
 */
@Composable
private fun PinGate(
    icon: ImageVector,
    title: String,
    hint: String,
    attempt: suspend (String) -> PinAttempt,
    pinWait: suspend () -> PinWait,
    onAccepted: (String) -> Unit,
    bottom: @Composable () -> Unit,
) {
    var digits by remember { mutableStateOf("") }
    var wrongLeft by remember { mutableStateOf<Int?>(null) }
    var waitMs by remember { mutableLongStateOf(0L) }
    var checking by remember { mutableStateOf(false) }
    var attempts by remember { mutableIntStateOf(0) }
    var wrong by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(attempts) {
        while (true) {
            val w = pinWait()
            waitMs = w.remainingMs
            wrongLeft = if (wrong && w.remainingMs <= 0) triesBeforeWait(w.failures) else null
            if (w.remainingMs <= 0) break
            delay(minOf(w.remainingMs, TICK_MS))
        }
    }

    PinPage(icon, title) {
        val message = when {
            waitMs > 0 -> "输错太多次，请 ${waitText(waitMs)}后再试"
            wrongLeft != null -> "密码不对，还能再试 $wrongLeft 次就要等待"
            else -> null
        }
        Text(
            message ?: hint,
            color = if (message != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(SmallGap))
        PinDots(digits.length)
        Spacer(Modifier.height(PadGap))
        PinPad(
            enabled = !checking && waitMs <= 0,
            onDigit = { c ->
                if (digits.length < PinPolicy.LENGTH) {
                    digits += c
                    if (digits.length == PinPolicy.LENGTH) {
                        val pin = digits
                        checking = true
                        scope.launch {
                            val result = attempt(pin)
                            checking = false
                            digits = ""
                            if (result == PinAttempt.Accepted) {
                                wrong = false
                                onAccepted(pin)
                            } else {
                                wrong = result == PinAttempt.Wrong
                                attempts++
                            }
                        }
                    }
                }
            },
            onBackspace = { digits = digits.dropLast(1) },
        )
        Spacer(Modifier.height(SmallGap))
        bottom()
    }
}

/**
 * 设这本账本的新密码（效果图 ②）：先输 6 位，再输一次确认；两次不一样提示“两次输的不一样，请重新设置”并从头来。
 * 两次一样交给 [submit]，它返回给用户看的话（被拒）或 null（设好了）。“取消”或返回键什么都不改。
 */
@Composable
fun LedgerPinSetupScreen(
    ledgerName: String,
    submit: suspend (pin: String, confirm: String) -> String?,
    onCancel: () -> Unit,
) {
    var first by remember { mutableStateOf<String?>(null) }
    var digits by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onCancel)

    PinPage(Icons.Filled.Lock, if (first == null) "设置“$ledgerName”的密码" else "再输一次确认") {
        Text(
            error ?: "6 位数字，不能和应用锁密码一样",
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(SmallGap))
        PinDots(digits.length)
        Spacer(Modifier.height(PadGap))
        PinPad(
            enabled = !busy,
            onDigit = { c ->
                if (digits.length < PinPolicy.LENGTH) {
                    digits += c
                    if (digits.length == PinPolicy.LENGTH) {
                        val pin = digits
                        digits = ""
                        val firstPin = first
                        when {
                            firstPin == null -> { first = pin; error = null }
                            firstPin != pin -> { first = null; error = MISMATCH }
                            else -> {
                                busy = true
                                scope.launch {
                                    val message = submit(firstPin, pin)
                                    busy = false
                                    first = null
                                    error = message
                                }
                            }
                        }
                    }
                }
            },
            onBackspace = { digits = digits.dropLast(1) },
        )
        Spacer(Modifier.height(SmallGap))
        TextButton(onClick = onCancel) { Text("取消") }
    }
}

/** 锁页、输应用锁密码、设新密码共用的版式：盖住整屏，居中。 */
@Composable
private fun PinPage(icon: ImageVector, title: String, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(SmallGap))
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(SmallGap))
            content()
        }
    }
}

/** 已经连错 [failures] 次，再错几次就要等待（第 5 次错开始等，见 [LockoutPolicy]）。 */
private fun triesBeforeWait(failures: Int): Int = generateSequence(1) { it + 1 }.first { LockoutPolicy.waitMs(failures + it) > 0 }

private const val TICK_MS = 500L

/** 不足 1 秒按 1 秒显示：“30 秒”“5 分 0 秒”。 */
private fun waitText(ms: Long): String {
    val seconds = (ms + 999) / 1000
    return if (seconds < 60) "$seconds 秒" else "${seconds / 60} 分 ${seconds % 60} 秒"
}
