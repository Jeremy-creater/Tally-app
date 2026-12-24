package app.tally.ui.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tally.core.lock.PinPolicy
import app.tally.security.BiometricGate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 锁屏：盖住整个 App。输满 6 位自动校验；不对显示“密码错误”并清空重输。
 * 连错太多次时显示倒计时（[waitRemainingMs]），期间密码键盘不能按，指纹照常可用。
 * 有可用的指纹时，显示“用指纹解锁”，并在锁屏出现时自动弹一次系统验证框。
 */
@Composable
fun LockScreen(
    verifyPin: suspend (String) -> Boolean,
    biometric: BiometricGate?,
    onBiometricSuccess: () -> Unit,
    waitRemainingMs: suspend () -> Long = { 0L },
) {
    var digits by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var waitMs by remember { mutableStateOf(0L) }
    var waited by remember { mutableStateOf(false) }
    var attempts by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(biometric) { biometric?.prompt(onBiometricSuccess) }
    // 打开锁屏和每次试完密码后读一次剩余时间；还要等就每隔不到 1 秒再读
    LaunchedEffect(attempts) {
        while (true) {
            waitMs = waitRemainingMs()
            if (waitMs <= 0) break
            wrong = false
            waited = true
            delay(minOf(waitMs, TICK_MS))
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("输入密码", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(SmallGap))
            Text(
                when {
                    waitMs > 0 -> "密码错误次数过多，请 ${waitText(waitMs)}后再试"
                    wrong -> "密码错误"
                    waited -> "可以再试了"
                    else -> " "
                },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(SmallGap))
            PinDots(digits.length)
            Spacer(Modifier.height(PadGap))
            PinPad(
                enabled = !checking && waitMs <= 0,
                onDigit = { c ->
                    if (digits.length < PinPolicy.LENGTH) {
                        digits += c
                        wrong = false
                        waited = false
                        if (digits.length == PinPolicy.LENGTH) {
                            val pin = digits
                            checking = true
                            scope.launch {
                                val ok = verifyPin(pin)
                                checking = false
                                if (!ok) {
                                    wrong = true
                                    digits = ""
                                    attempts++
                                }
                            }
                        }
                    }
                },
                onBackspace = { digits = digits.dropLast(1) },
            )
            if (biometric != null) {
                Spacer(Modifier.height(SmallGap))
                TextButton(onClick = { biometric.prompt(onBiometricSuccess) }) { Text("用指纹解锁") }
            }
        }
    }
}

private const val TICK_MS = 500L

/** 不足 1 秒按 1 秒显示：“30 秒”“5 分 0 秒”。 */
private fun waitText(ms: Long): String {
    val seconds = (ms + 999) / 1000
    return if (seconds < 60) "$seconds 秒" else "${seconds / 60} 分 ${seconds % 60} 秒"
}
