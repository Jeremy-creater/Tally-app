package app.tally.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.tally.core.money.KeypadAction
import app.tally.ui.theme.tabular

private val KEY_HEIGHT = 54.dp
private val KEY_GAP = 6.dp

/** 记账用的数字键盘，四列一样宽：数字、小数点、0、00，最右一列是退格、清空和占两行的“保存”。输入规则在 core 的 AmountKeypad 里。 */
@Composable
fun Keypad(onKey: (KeypadAction) -> Unit, onSave: () -> Unit, saveEnabled: Boolean, modifier: Modifier = Modifier) {
    fun digit(d: Int) = listOf<KeypadAction>(KeypadAction.Digit(d))
    // “00”就是连按两次 0，上限和两位小数的规则自然跟着走
    val columns = listOf(
        listOf("7" to digit(7), "4" to digit(4), "1" to digit(1), "." to listOf(KeypadAction.Dot)),
        listOf("8" to digit(8), "5" to digit(5), "2" to digit(2), "0" to digit(0)),
        listOf("9" to digit(9), "6" to digit(6), "3" to digit(3), "00" to digit(0) + digit(0)),
    )
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
            for (column in columns) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                    for ((label, actions) in column) TextKey(label) { actions.forEach(onKey) }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                Key({ onKey(KeypadAction.Backspace) }) {
                    Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "退格")
                }
                TextKey("清空") { onKey(KeypadAction.Clear) }
                Button(
                    onClick = onSave,
                    enabled = saveEnabled,
                    modifier = Modifier.fillMaxWidth().height(KEY_HEIGHT * 2 + KEY_GAP),
                    shape = RoundedCornerShape(12.dp),
                    // 默认左右留白太宽，大字体下“保存”会折行
                    contentPadding = PaddingValues(0.dp),
                ) { Text("保存", style = MaterialTheme.typography.titleLarge) }
            }
        }
    }
}

@Composable
private fun TextKey(label: String, onClick: () -> Unit) {
    Key(onClick) { Text(label, style = MaterialTheme.typography.headlineSmall.tabular()) }
}

@Composable
private fun Key(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(KEY_HEIGHT).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}
