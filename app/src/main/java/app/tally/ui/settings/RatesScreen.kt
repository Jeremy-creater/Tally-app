package app.tally.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tally.core.money.Currency
import app.tally.ui.manage.BackTopBar

/** 汇率：1 美元 = 多少元；USDT、USDC 默认跟随美元，也可以单独填。保存后回到设置页。 */
@Composable
fun RatesScreen(vm: SettingsViewModel, session: Int, onDone: () -> Unit) {
    LaunchedEffect(session) { vm.open(session) }
    val state by vm.state.collectAsStateWithLifecycle()
    val mine = state.session == session
    LaunchedEffect(mine, state.finished) { if (mine && state.finished) onDone() }

    Scaffold(topBar = { BackTopBar("汇率", onDone) }) { padding ->
        if (!mine || !state.loaded) {
            Box(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "记外币时按这里的汇率折成人民币，记下后不再变。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RateInput("1 美元 = ? 元", state.usd) { vm.edit(Currency.USD, it) }
                    FollowRow("USDT 跟随美元", state.usdt.follow) { vm.setFollow(Currency.USDT, it) }
                    if (!state.usdt.follow) RateInput("1 USDT = ? 元", state.usdt) { vm.edit(Currency.USDT, it) }
                    FollowRow("USDC 跟随美元", state.usdc.follow) { vm.setFollow(Currency.USDC, it) }
                    if (!state.usdc.follow) RateInput("1 USDC = ? 元", state.usdc) { vm.edit(Currency.USDC, it) }
                }
            }
            Button(onClick = vm::save, modifier = Modifier.fillMaxWidth()) { Text("保存") }
        }
    }
}

@Composable
private fun RateInput(label: String, field: RateField, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = field.text,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        isError = field.error != null,
        supportingText = field.error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

@Composable
private fun FollowRow(label: String, follow: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = follow, onCheckedChange = onChange)
    }
}
