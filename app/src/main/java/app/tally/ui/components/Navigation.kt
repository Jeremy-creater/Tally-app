package app.tally.ui.components

import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.sp
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.tally.core.ledger.BarItem
import app.tally.core.ledger.BottomBarLayout
import app.tally.core.ledger.LedgerType
import app.tally.ui.Labels
import java.time.YearMonth

/** 收支账本底部的四个页签（图标见 [BarItem]）。中间的“记一笔”不是页签。 */
enum class Tab(val label: String) {
    BOOK("记账"),
    REPORT("报表"),
    BUDGET("预算"),
    SETTINGS("设置"),
}

/** 加号圆（含外圈）的直径，和它高出白色导航条的部分。 */
private val PlusSize = 70.dp
private val PlusRise = 24.dp

/** 顶部居中，除不尽时往左取整：和导航条里中间那一格的取整一致，加号不会比两边页签偏出一个像素。 */
private val TopCenterRoundedDown = Alignment { size, space, _ -> IntOffset((space.width - size.width) / 2, 0) }

/** 底栏一格的图标：没选中用线框，选中用实心。中间的“＋”另画，不在这里。 */
private fun BarItem.icons(): Pair<ImageVector, ImageVector> = when (this) {
    BarItem.BOOK -> Icons.Outlined.ReceiptLong to Icons.Filled.ReceiptLong
    BarItem.REPORT -> Icons.Outlined.PieChart to Icons.Filled.PieChart
    BarItem.BUDGET -> Icons.Outlined.AccountBalanceWallet to Icons.Filled.AccountBalanceWallet
    BarItem.OVERVIEW -> Icons.Outlined.BarChart to Icons.Filled.BarChart
    BarItem.FLOW -> Icons.Outlined.Description to Icons.Filled.Description
    BarItem.EXCHANGE -> Icons.Outlined.SwapHoriz to Icons.Filled.SwapHoriz
    BarItem.SETTINGS -> Icons.Outlined.Settings to Icons.Filled.Settings
    BarItem.ADD -> Icons.Filled.Add to Icons.Filled.Add
}

private fun Tab.item(): BarItem = when (this) {
    Tab.BOOK -> BarItem.BOOK
    Tab.REPORT -> BarItem.REPORT
    Tab.BUDGET -> BarItem.BUDGET
    Tab.SETTINGS -> BarItem.SETTINGS
}

/** 收支账本的底栏（记账、报表、＋、预算、设置），页签用 [Tab]。 */
@Composable
fun TallyBottomBar(current: Tab, onTab: (Tab) -> Unit, onAdd: () -> Unit) {
    TallyBottomBar(
        layout = BottomBarLayout.of(LedgerType.CASHBOOK),
        current = current.item(),
        onItem = { item -> Tab.entries.firstOrNull { it.item() == item }?.let(onTab) },
        onAdd = onAdd,
    )
}

/**
 * 浮在页面底部的白色导航条，格子按 [layout]（[BottomBarLayout.of] 按账本类型给出）从左到右排，五格一样宽；
 * 其中的 [BarItem.ADD] 是凸出的大圆加号“记一笔”，点它调 [onAdd]，点其他格调 [onItem]。
 * 加号高出导航条的部分也算在这个组件的范围里，所以不会被裁掉，整个圆都点得到。
 */
@Composable
fun TallyBottomBar(layout: List<BarItem>, current: BarItem, onItem: (BarItem) -> Unit, onAdd: () -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
        Surface(
            Modifier.fillMaxWidth().padding(top = PlusRise),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 6.dp,
        ) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                for (item in layout) {
                    if (item == BarItem.ADD) Spacer(Modifier.weight(1f)) else TabItem(item, current, onItem)
                }
            }
        }
        AddButton(onAdd, Modifier.align(TopCenterRoundedDown))
    }
}

@Composable
private fun RowScope.TabItem(item: BarItem, current: BarItem, onItem: (BarItem) -> Unit) {
    val selected = item == current
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val (icon, selectedIcon) = item.icons()
    Column(
        Modifier.weight(1f).heightIn(min = 62.dp).clip(RoundedCornerShape(18.dp))
            .selectable(selected = selected, role = Role.Tab, onClick = { onItem(item) }),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(if (selected) selectedIcon else icon, contentDescription = null, Modifier.size(26.dp), tint = color)
        }
        Text(item.label, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** 大圆加号，不带文字；外面一圈是页面底色，把它和导航条分开。 */
@Composable
private fun AddButton(onAdd: () -> Unit, modifier: Modifier) {
    Box(
        modifier.size(PlusSize).clip(CircleShape).clickable(role = Role.Button, onClick = onAdd)
            .background(MaterialTheme.colorScheme.background).padding(5.dp)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Add, contentDescription = "记一笔", Modifier.size(34.dp), tint = MaterialTheme.colorScheme.onPrimary)
    }
}

private val MonthArrowWidth = 32.dp

/** 记账页顶上的换月。 */
@Composable
fun MonthSwitcher(month: YearMonth, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious, modifier = Modifier.width(MonthArrowWidth)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一月")
        }
        // 旁边还有账本名和搜索：放不下就缩小，不折行（F18-6）
        val style = MaterialTheme.typography.titleLarge
        BasicText(
            Labels.month(month),
            Modifier.weight(1f, fill = false),
            style = style.copy(color = LocalContentColor.current),
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
        )
        IconButton(onClick = onNext, modifier = Modifier.width(MonthArrowWidth)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一月")
        }
    }
}
