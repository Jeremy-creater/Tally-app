package app.tally.ui.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.tally.core.lock.PinPolicy

/** 已输入几位：6 个圆点，填满的表示已输入。不显示数字本身。 */
@Composable
fun PinDots(count: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.semantics { contentDescription = "已输入 $count 位" },
    ) {
        repeat(PinPolicy.LENGTH) { i ->
            val filled = i < count
            Box(
                Modifier.size(14.dp).clip(CircleShape)
                    .background(if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                    .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

/** 密码数字键盘：1–9、0、退格。不用系统输入框，避免密码进输入法。 */
@Composable
fun PinPad(onDigit: (Char) -> Unit, onBackspace: () -> Unit, enabled: Boolean = true) {
    val rows = listOf("123", "456", "789")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        for (r in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { for (c in r) DigitKey(c, onDigit, enabled) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Spacer(Modifier.width(KEY))
            DigitKey('0', onDigit, enabled)
            Box(
                Modifier.size(KEY).clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onBackspace),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "退格") }
        }
    }
}

private val KEY = 72.dp

@Composable
private fun RowScope.DigitKey(c: Char, onDigit: (Char) -> Unit, enabled: Boolean) {
    Box(
        Modifier.size(KEY).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled) { onDigit(c) },
        contentAlignment = Alignment.Center,
    ) { Text(c.toString(), style = MaterialTheme.typography.headlineSmall) }
}

internal val PadGap = 24.dp
internal val SmallGap = 8.dp
