package app.tally.ui.invest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.Tone
import app.tally.ui.theme.tabular

/**
 * 更新现价（PRD F12-6、F13-12，效果图 ⑦）：按组合分块列出持仓，名字下面是上次的价，填的时候就显示涨跌；
 * 下面是自带键盘（“下一个”“完成”），“完成”和右上角“保存 N 个”一样。填了没存就返回先问一句。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvestPriceBatchScreen(vm: InvestPriceBatchViewModel, session: Int, onClose: () -> Unit) {
    LaunchedEffect(session) { vm.open(session) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 还没换成这次的会话时，上一次的内容不画
    val ui = state.takeIf { it.session == session } ?: PriceBatchUi()
    if (ui.done) LaunchedEffect(session) { onClose() }
    val leave = { if (vm.requestLeave()) onClose() }
    BackHandler(onBack = leave)
    val changes = ui.result.changeBp

    Scaffold(
        modifier = Modifier.testTag(INVEST_PRICES_TAG),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                title = { Text("更新现价") },
                actions = {
                    Button(onClick = vm::save, enabled = ui.canSave, modifier = Modifier.padding(end = 12.dp)) {
                        Text("保存 ${ui.filled} 个")
                    }
                },
            )
        },
        bottomBar = {
            Column {
                // 提示固定在键盘上面：不对的那行可能滚出屏幕了
                ui.message?.let {
                    Text(
                        it,
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                TradeKeypad(
                    onKey = vm::key,
                    onNext = vm::next,
                    onSave = vm::save,
                    saveEnabled = ui.canSave,
                    nextLabel = "下一个",
                    saveLabel = "完成",
                )
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                !ui.loaded -> {}
                ui.failed -> {
                    Text("读取数据出错，现价暂时填不了", color = MaterialTheme.colorScheme.error)
                    Button(onClick = vm::retry) { Text("重试") }
                }
                ui.groups.isEmpty() -> Text("现在没有持仓，不用填现价", style = MaterialTheme.typography.bodyLarge)
                else -> {
                    Text(
                        "打开行情 App 对着填，一屏搞定；不改的留空。填完自动算涨跌。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            for (group in ui.groups) {
                                GroupTitle(group)
                                for (row in group.rows) {
                                    key(row.securityId) {
                                        PriceRow(
                                            row,
                                            text = ui.texts[row.securityId].orEmpty(),
                                            changeBp = changes[row.securityId],
                                            error = ui.errors[row.securityId],
                                            focused = ui.focused == row.securityId,
                                            onFocus = { vm.focus(row.securityId) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    if (ui.confirmDiscard) {
        AlertDialog(
            onDismissRequest = vm::cancelDiscard,
            text = { Text("填的现价还没保存，要放弃吗？") },
            confirmButton = { TextButton(onClick = { vm.cancelDiscard(); onClose() }) { Text("放弃") } },
            dismissButton = { TextButton(onClick = vm::cancelDiscard) { Text("取消") } },
        )
    }
}

@Composable
private fun GroupTitle(group: PriceGroupUi) {
    Row(
        Modifier.padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(group.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(
            group.currency.code,
            Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PriceRow(
    row: PriceRowUi,
    text: String,
    changeBp: Long?,
    error: String?,
    focused: Boolean,
    onFocus: () -> Unit,
) {
    // “下一个”跳到屏幕外的行时滚过去
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(focused, error) { if (focused) view.bringIntoView() }
    val dark = isSystemInDarkTheme()
    val up = if (dark) Color(0xFFFF8A80) else Color(0xFFC64C44)
    val down = if (dark) Color(0xFF6FCF97) else Color(0xFF5A9438)
    Column(
        Modifier.fillMaxWidth()
            .bringIntoViewRequester(view)
            .testTag(INVEST_PRICE_ROW_TAG)
            .selectable(selected = focused, onClick = onFocus)
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(row.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    row.last,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (changeBp != null) {
                val tone = InvestFormat.tone(changeBp)
                Text(
                    InvestFormat.percent(changeBp),
                    Modifier.semantics { this[InvestTone] = tone },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = when (tone) {
                        Tone.UP -> up
                        Tone.DOWN -> down
                        Tone.FLAT -> MaterialTheme.colorScheme.onSurface
                    },
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    if (focused || error != null) 2.dp else 1.dp,
                    when {
                        error != null -> MaterialTheme.colorScheme.error
                        focused -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.outlineVariant
                    },
                ),
            ) {
                Text(
                    if (text.isEmpty()) "不改" else grouped(text),
                    Modifier.widthIn(min = 104.dp).heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                    textAlign = TextAlign.End,
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = if (text.isEmpty()) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        error?.let {
            Text(it, Modifier.fillMaxWidth(), textAlign = TextAlign.End, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}
