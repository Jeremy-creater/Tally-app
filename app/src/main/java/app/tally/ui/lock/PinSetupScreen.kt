package app.tally.ui.lock

import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tally.core.lock.PinPolicy

/**
 * 设置应用锁密码：先输 6 位，再输一次确认；两次不一样就提示“两次输入不一致”，从头再来。
 * 两次一致才交给 [onDone]；“取消”或返回键不改任何设置。
 */
@Composable
fun PinSetupScreen(onDone: (String) -> Unit, onCancel: () -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var digits by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    BackHandler(onBack = onCancel)

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(if (first == null) "设置 6 位密码" else "再输入一次", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(SmallGap))
            Text(
                if (mismatch) "两次输入不一致" else " ",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(SmallGap))
            PinDots(digits.length)
            Spacer(Modifier.height(PadGap))
            PinPad(
                onDigit = { c ->
                    if (digits.length < PinPolicy.LENGTH) {
                        digits += c
                        if (digits.length == PinPolicy.LENGTH) {
                            val pin = digits
                            digits = ""
                            val firstPin = first
                            when {
                                !PinPolicy.isValid(pin) -> mismatch = false
                                firstPin == null -> { first = pin; mismatch = false }
                                firstPin == pin -> onDone(pin)
                                else -> { first = null; mismatch = true }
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
}
