package app.tally.ui.ledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tally.data.meta.Ledger
import app.tally.ui.manage.BackTopBar

/**
 * 当前账本的库文件读不出来时代替账本里的全部页面：说清楚、文件没动，还能换账本（左上角或按钮）和从备份恢复。
 * 这里一行都不读这本账本的库。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DamagedLedgerScreen(
    ledger: Ledger,
    status: String?,
    busy: Boolean,
    onSwitch: () -> Unit,
    onRestore: () -> Unit,
) {
    Scaffold(topBar = { TopAppBar(title = { LedgerNameButton(ledger, onClick = onSwitch) }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("这本账本读不出来", style = MaterialTheme.typography.titleMedium)
            Text(
                "账本「${ledger.name}」的数据文件损坏，或者打不开。这个文件原样留在手机里，没有删除也没有改动。",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text("可以换到别的账本，或者从备份文件恢复。", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onSwitch, modifier = Modifier.fillMaxWidth()) { Text("换一本账本") }
            OutlinedButton(onClick = onRestore, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("从备份恢复") }
            status?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        }
    }
}

/**
 * 自动记账页要改的那本（“自动记账和小部件记到”的账本）读不出来、当前账本是好的：说清楚是哪一本、文件没动。
 * 这里一行都不读那本的库。
 */
@Composable
fun DamagedTargetScreen(name: String, onBack: () -> Unit) {
    Scaffold(topBar = { BackTopBar("自动记账", onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("记到的账本「$name」读不出来", style = MaterialTheme.typography.titleMedium)
            Text(
                "它的数据文件损坏，或者打不开，现在不会自动记账。这个文件原样留在手机里，没有删除也没有改动。",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "可以回到设置页，把“自动记账和小部件记到”换成别的账本；也可以从备份恢复。",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
