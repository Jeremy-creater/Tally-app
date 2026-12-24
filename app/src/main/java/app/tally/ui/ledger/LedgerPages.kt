package app.tally.ui.ledger

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tally.core.ledger.LedgerColor
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.lock.PinPolicy
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerIcons
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.Ledger
import app.tally.ui.lock.PinDots
import app.tally.ui.lock.PinPad

/** 调色板颜色的中文名（读屏和颜色选择用）。认不出的 key 原样返回。 */
fun ledgerColorName(key: String): String = when (key) {
    "green" -> "深绿"
    "navy" -> "藏青"
    "brown" -> "棕色"
    "purple" -> "紫色"
    "rose" -> "玫红"
    "teal" -> "青绿"
    "blue" -> "蓝色"
    "orange" -> "橙色"
    else -> key
}

/** 名字不行时给用户看的话；名字可以时是 null。 */
fun LedgerNameResult.message(): String? = when (this) {
    is LedgerNameResult.Ok -> null
    LedgerNameResult.Blank -> "名字不能为空"
    LedgerNameResult.TooLong -> "最多 ${app.tally.core.ledger.LedgerName.MAX_LENGTH} 个字"
    LedgerNameResult.Duplicate -> "已有同名账本"
}

/** 投资账本可选的记账本位币：存的代码 → 显示的名字。第一项人民币是默认。 */
val BASE_CURRENCIES: List<Pair<String, String>> = listOf(
    "CNY" to "人民币",
    "USD" to "美元",
    "USDT" to "USDT",
    "USDC" to "USDC",
    "HKD" to "港币",
)

/** 新建账本页填好的内容。[baseCurrency] 只对投资账本有意义。 */
data class NewLedgerForm(val type: LedgerType, val name: String, val iconKey: String, val colorKey: String, val baseCurrency: String)

/** 账本颜色在当前深浅模式下的主色。 */
@Composable
internal fun LedgerColor.primaryColor(): Color = Color(if (isSystemInDarkTheme()) dark.primary else light.primary)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        actions = { actions() },
    )
}

@Composable
private fun SectionCard(title: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

/**
 * 新建账本页：先选类型（收支账本 / 投资账本），选了才出现名字、图标和颜色；投资账本还要选记账本位币（默认人民币）。
 * 点右上角“创建”把填好的交给 [onCreate]，它通过回调告诉结果：null 表示建好了（调用方切到新账本），
 * 否则在名字下面显示这句话，什么都不建。改名字时提示消失。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewLedgerScreen(onCreate: (NewLedgerForm, (String?) -> Unit) -> Unit, onBack: () -> Unit) {
    var type by rememberSaveable { mutableStateOf<LedgerType?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var iconKey by rememberSaveable { mutableStateOf<String?>(null) }
    var colorKey by rememberSaveable { mutableStateOf(LedgerPalette.colors.first().key) }
    var currency by rememberSaveable { mutableStateOf(LedgerDefaults.baseCurrency) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val chosen = type

    Scaffold(
        topBar = {
            PageTopBar("新建账本", onBack) {
                Button(
                    onClick = {
                        val t = chosen ?: return@Button
                        busy = true
                        val form = NewLedgerForm(t, name, iconKey ?: LedgerDefaults.icon(t), colorKey, currency)
                        onCreate(form) { msg -> busy = false; error = msg }
                    },
                    enabled = chosen != null && !busy,
                    modifier = Modifier.padding(end = 8.dp),
                ) { Text("创建") }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard("账本类型") {
                TypeOption(LedgerType.CASHBOOK, "记收入和支出，有分类、报表、预算（和生活账本一样）", chosen) { type = it }
                TypeOption(LedgerType.INVESTMENT, "持仓、买卖、分红、盈亏、货币兑换", chosen) { type = it }
            }
            if (chosen != null) {
                SectionCard {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("名字") },
                        singleLine = true,
                        isError = error != null,
                        supportingText = error?.let { { Text(it) } },
                    )
                    Text("图标", style = MaterialTheme.typography.titleSmall)
                    IconPicker(iconKey ?: LedgerDefaults.icon(chosen)) { iconKey = it }
                }
                SectionCard("颜色") {
                    ColorPicker(colorKey) { colorKey = it }
                    Text(
                        "颜色用在这本账本的按钮、底栏和账本名上，一眼分清在哪本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (chosen == LedgerType.INVESTMENT) {
                    SectionCard("投资账本的初始设置") {
                        Text("记账本位币", style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((code, label) in BASE_CURRENCIES) {
                                Choice(label, selected = currency == code) { currency = code }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TypeOption(type: LedgerType, description: String, chosen: LedgerType?, onPick: (LedgerType) -> Unit) {
    val selected = chosen == type
    Surface(
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = { onPick(type) }),
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(LedgerIcons.of(LedgerDefaults.icon(type)).emoji, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(type.label(), style = MaterialTheme.typography.titleSmall)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** 一个可选的小块（本位币）。 */
@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.clip(RoundedCornerShape(50)).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

/** 选图标：全部账本图标排成几行，选中的有边框。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IconPicker(selectedKey: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (icon in LedgerIcons.all) {
            val selected = icon.key == selectedKey
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                    .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onPick(icon.key) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(icon.emoji, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** 选颜色：调色板的 8 个圆点，选中的打勾；读屏读“颜色：深绿”。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorPicker(selectedKey: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (color in LedgerPalette.colors) {
            val selected = color.key == selectedKey
            val fill = color.primaryColor()
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(fill)
                    .border(if (selected) 3.dp else 0.dp, if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onPick(color.key) })
                    .semantics { contentDescription = "颜色：" + ledgerColorName(color.key) },
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    val tick = Color(if (isSystemInDarkTheme()) color.dark.onPrimary else color.light.onPrimary)
                    Icon(Icons.Filled.Check, contentDescription = null, tint = tick, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/**
 * 管理账本页：按顺序列出全部账本，每本可以上移、下移、编辑（名字、图标、颜色，在页面里展开，不另开窗口）、删除。
 * 编辑“保存”交给 [onEdit]，回调告诉结果：null 是改好了（收起），否则在名字下面显示这句话，什么都不改。
 * 删除要确认两次，任何一步点“取消”都不删；确认后交给 [onDelete]。只剩一本时“删除”点不了，并写明“至少保留一本”。
 * [lockedIds] 里的账本开着账本密码（F22-6）：改成一个要先输它密码的框。
 */
@Composable
fun LedgerManageScreen(
    ledgers: List<Ledger>,
    onMove: (id: Long, toIndex: Int) -> Unit,
    onEdit: (id: Long, name: String, iconKey: String, colorKey: String, done: (String?) -> Unit) -> Unit,
    onDelete: (id: Long, pin: String?, done: (LedgerDeleteResult?) -> Unit) -> Unit,
    onBack: () -> Unit,
    lockedIds: Set<Long> = emptySet(),
) {
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    var deleting by rememberSaveable { mutableStateOf<Long?>(null) }
    var secondStep by rememberSaveable { mutableStateOf(false) }
    // 删的时候才发现开着账本密码（列表还没读到）：改用要密码的框
    var askPinFor by rememberSaveable { mutableStateOf<Long?>(null) }
    val canDelete = ledgers.size > 1

    Scaffold(topBar = { PageTopBar("管理账本", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ledgers.forEachIndexed { index, ledger ->
                if (editing == ledger.id) {
                    LedgerEditor(
                        ledger = ledger,
                        onSave = { name, icon, color, done ->
                            onEdit(ledger.id, name, icon, color) { msg -> if (msg == null) editing = null; done(msg) }
                        },
                        onCancel = { editing = null },
                    )
                } else {
                    ManageRow(
                        ledger = ledger,
                        canUp = index > 0,
                        canDown = index < ledgers.lastIndex,
                        canDelete = canDelete,
                        onUp = { onMove(ledger.id, index - 1) },
                        onDown = { onMove(ledger.id, index + 1) },
                        onEdit = { editing = ledger.id },
                        onDelete = { deleting = ledger.id; secondStep = false },
                    )
                }
            }
            if (!canDelete) {
                Text("至少保留一本", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    val target = ledgers.firstOrNull { it.id == deleting }
    if (target != null) {
        val cancel = { deleting = null; secondStep = false; askPinFor = null }
        if (target.id in lockedIds || target.id == askPinFor) {
            PinDeleteDialog(
                name = target.name,
                onDelete = { pin, done -> onDelete(target.id, pin, done) },
                onDeleted = cancel,
                onCancel = cancel,
            )
        } else if (!secondStep) {
            AlertDialog(
                onDismissRequest = cancel,
                title = { Text("删除“${target.name}”？") },
                text = { Text(deleteWarning(target.type)) },
                confirmButton = { TextButton(onClick = { secondStep = true }) { Text("继续") } },
                dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
            )
        } else {
            AlertDialog(
                onDismissRequest = cancel,
                title = { Text("再确认一次") },
                text = { Text("删除后找不回来。确定删除“${target.name}”吗？") },
                confirmButton = {
                    TextButton(onClick = {
                        val id = target.id
                        cancel()
                        onDelete(id, null) { result ->
                            if (result == LedgerDeleteResult.PinRequired) { deleting = id; askPinFor = id }
                        }
                    }) {
                        Text("确定删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
            )
        }
    }
}

/**
 * 删开着账本密码的那本（F22-6，效果图 ⑦）：一个框代替两步确认，先输它的 6 位密码，输满 6 位“删除”才能点。
 * 输错显示提示、清空重输，账本不删；输错太多次显示要等多久。删掉了调 [onDeleted]。
 */
@Composable
private fun PinDeleteDialog(
    name: String,
    onDelete: (pin: String, done: (LedgerDeleteResult?) -> Unit) -> Unit,
    onDeleted: () -> Unit,
    onCancel: () -> Unit,
) {
    var digits by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("删除“$name”？") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(PIN_DELETE_TEXT)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                PinDots(digits.length)
                PinPad(
                    enabled = !busy,
                    onDigit = { c -> if (digits.length < PinPolicy.LENGTH) digits += c },
                    onBackspace = { digits = digits.dropLast(1) },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = digits.length == PinPolicy.LENGTH && !busy,
                onClick = {
                    val pin = digits
                    busy = true
                    onDelete(pin) { result ->
                        busy = false
                        digits = ""
                        when (result) {
                            is LedgerDeleteResult.Deleted, LedgerDeleteResult.NotFound -> onDeleted()
                            LedgerDeleteResult.WrongPin, LedgerDeleteResult.PinRequired -> error = "密码不对，请重新输入"
                            is LedgerDeleteResult.Waiting -> error = "输错太多次，请 ${(result.remainingMs + 999) / 1000} 秒后再试"
                            LedgerDeleteResult.LastLedger -> error = "至少保留一本"
                            null -> Unit
                        }
                    }
                },
            ) { Text("删除", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消") } },
    )
}

private const val PIN_DELETE_TEXT = "这本账本开着密码，先输入它的密码。删除后账目无法找回。"

/** 删账本第一个确认框里的话：按账本类型说清删掉的是什么。 */
private fun deleteWarning(type: LedgerType): String = when (type) {
    LedgerType.CASHBOOK -> "这本账本里的全部记录、分类、预算、周期账和设置都会删掉，不能恢复。其他账本和应用锁不受影响。"
    LedgerType.INVESTMENT ->
        "这本账本里的全部组合、标的、交易记录、兑换记录、现价、市场、参考汇率和设置都会删掉，不能恢复。" +
            "删之前建议先备份（这本账本的「设置 → 备份与恢复」）。其他账本和应用锁不受影响。"
}

@Composable
private fun ManageRow(
    ledger: Ledger,
    canUp: Boolean,
    canDown: Boolean,
    canDelete: Boolean,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(LedgerIcons.of(ledger.iconKey).emoji, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    ledger.name,
                    color = LedgerPalette.byKey(ledger.colorKey).primaryColor(),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(ledger.type.label(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onUp, enabled = canUp) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "上移 ${ledger.name}") }
            IconButton(onClick = onDown, enabled = canDown) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "下移 ${ledger.name}") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onEdit, modifier = Modifier.semantics { contentDescription = "编辑 ${ledger.name}" }) { Text("编辑") }
            TextButton(
                onClick = onDelete,
                enabled = canDelete,
                modifier = Modifier.semantics { contentDescription = "删除 ${ledger.name}" },
            ) { Text("删除", color = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun LedgerEditor(
    ledger: Ledger,
    onSave: (name: String, iconKey: String, colorKey: String, done: (String?) -> Unit) -> Unit,
    onCancel: () -> Unit,
) {
    var name by rememberSaveable(ledger.id) { mutableStateOf(ledger.name) }
    var iconKey by rememberSaveable(ledger.id) { mutableStateOf(ledger.iconKey) }
    var colorKey by rememberSaveable(ledger.id) { mutableStateOf(ledger.colorKey) }
    var error by remember(ledger.id) { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("编辑：${ledger.name}", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("名字") },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
            )
            Text("图标", style = MaterialTheme.typography.titleSmall)
            IconPicker(iconKey) { iconKey = it }
            Text("颜色", style = MaterialTheme.typography.titleSmall)
            ColorPicker(colorKey) { colorKey = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text("取消") }
                TextButton(onClick = { onSave(name, iconKey, colorKey) { msg -> error = msg } }) { Text("保存") }
            }
        }
    }
}
