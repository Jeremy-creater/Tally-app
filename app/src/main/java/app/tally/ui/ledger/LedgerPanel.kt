package app.tally.ui.ledger

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.isSystemInDarkTheme
import app.tally.core.ledger.LedgerIcons
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.Ledger

/** 首页左上角账本名按钮的测试标签。 */
const val LEDGER_BUTTON_TAG = "ledgerButton"

/** “我的账本”面板的测试标签。 */
const val LEDGER_PANEL_TAG = "ledgerPanel"

/** 账本类型的中文名。 */
fun LedgerType.label(): String = when (this) {
    LedgerType.CASHBOOK -> "收支账本"
    LedgerType.INVESTMENT -> "投资账本"
}

/** 首页左上角的账本名：图标 + 名字 + 小三角，底色是账本主色的浅色；点它打开“我的账本”。 */
@Composable
fun LedgerNameButton(ledger: Ledger, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.testTag(LEDGER_BUTTON_TAG),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(LedgerIcons.of(ledger.iconKey).emoji)
            Spacer(Modifier.width(6.dp))
            // 名字太长（或字很大）时省略，小三角总留着
            Text(ledger.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
    }
}

/** 账本自己的颜色（跟着深浅色）：面板里每本账本的名字用它。 */
@Composable
private fun ledgerColor(ledger: Ledger): Color {
    val c = LedgerPalette.byKey(ledger.colorKey)
    return Color(if (isSystemInDarkTheme()) c.dark.primary else c.light.primary)
}

/**
 * “我的账本”面板：从底部升起，盖在页面上（点外面的暗处关掉）。列出全部账本（图标、名字用账本颜色、类型），
 * 当前那本打勾；点一本就切过去。[canManage] 为假（单账本测试模式）时不显示“新建账本”“管理账本”。
 */
@Composable
fun LedgerPanel(
    ledgers: List<Ledger>,
    currentId: Long,
    canManage: Boolean,
    onPick: (Long) -> Unit,
    onNew: () -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        // 暗处和面板并排（不是包住面板），点暗处关掉；包住的话面板里的内容会被读屏并成一项
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
        Surface(
            // 点面板里的空处不关面板（只吃掉点击，不加读屏信息，免得把里面的账本行并成一项）
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().pointerInput(Unit) { detectTapGestures { } },
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()).testTag(LEDGER_PANEL_TAG),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("我的账本", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (canManage) TextButton(onClick = onManage) { Text("管理账本") }
                }
                for (ledger in ledgers) LedgerRow(ledger, ledger.id == currentId) { onPick(ledger.id) }
                if (canManage) {
                    HorizontalDivider()
                    TextButton(onClick = onNew, modifier = Modifier.fillMaxWidth()) { Text("新建账本") }
                }
            }
        }
    }
}

@Composable
private fun LedgerRow(ledger: Ledger, selected: Boolean, onClick: () -> Unit) {
    val color = ledgerColor(ledger)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(LedgerIcons.of(ledger.iconKey).emoji, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(ledger.name, color = color, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ledger.type.label(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
    }
}
