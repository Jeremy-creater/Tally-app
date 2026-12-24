package app.tally.ui.report

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

/** [flow] 进页面之后每变一次做一次 [action]；进页面时的值不算。给只增不减的“有变化”计数用。 */
@Composable
internal fun <T> OnLaterChange(flow: StateFlow<T>, action: () -> Unit) {
    val value by flow.collectAsStateWithLifecycle()
    val atEntry = remember(flow) { value }
    LaunchedEffect(value) { if (value != atEntry) action() }
}
