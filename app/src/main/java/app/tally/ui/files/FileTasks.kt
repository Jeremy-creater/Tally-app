package app.tally.ui.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withResumed
import app.tally.core.export.DateRangeFilter
import app.tally.data.ExportRepository
import app.tally.security.AppLockObserver
import app.tally.security.LedgerLockObserver
import app.tally.security.LockGate
import app.tally.ui.backup.AppBackupViewModel
import app.tally.ui.invest.InvestExportKind
import app.tally.ui.invest.InvestExportViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

data class FileTaskState(
    val busy: Boolean = false,
    val exportStatus: String? = null,
)

/** 当前账本的导出和它的结果。放在 ViewModel 里，锁屏盖住页面时进行中的操作和结果都不会丢。整机备份在 [AppBackupViewModel]。 */
class FileTaskViewModel(
    private val export: ExportRepository,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(FileTaskState())
    val state: StateFlow<FileTaskState> = _state.asStateFlow()

    /** 清掉上次的提示（重新进入页面、重新选文件时）。 */
    fun clear() = _state.update { FileTaskState(busy = it.busy) }

    /** [dates] 为 null 表示全部。 */
    fun exportCsv(uri: Uri, dates: Pair<LocalDate, LocalDate>?) = run {
        val status = try {
            val range = dates?.let { DateRangeFilter(it.first, it.second, zone) }
            "已导出 ${export.export(uri, range)} 条"
        } catch (e: Exception) {
            "导出失败：没能写入这个文件，请换个位置再试"
        }
        _state.update { it.copy(exportStatus = status) }
    }

    private fun run(task: suspend () -> Unit) {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            task()
            _state.update { it.copy(busy = false) }
        }
    }
}

/** 打开系统的“保存文件”界面导出 CSV。 */
class FilePickers(val saveCsv: (fileName: String, dates: Pair<LocalDate, LocalDate>?) -> Unit)

/** 打开系统的“保存文件”界面导出投资账本的 CSV。 */
class InvestPickers(val saveCsv: (kind: InvestExportKind, fileName: String) -> Unit)

/** 打开系统的“保存文件 / 打开文件 / 选择文件夹”界面备份和恢复；[turnOffAuto] 关掉自动备份并放掉文件夹授权。 */
class BackupPickers(
    val saveBackup: (fileName: String) -> Unit,
    val openBackup: () -> Unit,
    val chooseFolder: () -> Unit = {},
    val turnOffAuto: () -> Unit = {},
)

/**
 * 必须放在锁屏判断之前：在系统文件界面停久了回来 App 会上锁，接结果的地方要一直在。
 * 选好的文件先记着，等界面回到前台（那时已判断过要不要上锁）并且没锁着，才读写。
 * 打开系统界面前告诉 [ledgerLock] 这是 App 自己打开的（回来不要账本密码，F22-3）；结果回来（含取消）或打不开时收回。
 */
@Composable
fun rememberFilePickers(tasks: FileTaskViewModel, lock: AppLockObserver, ledgerLock: LedgerLockObserver): FilePickers {
    var csvTarget by rememberSaveable { mutableStateOf<Uri?>(null) }
    var csvDates by rememberSaveable { mutableStateOf<Pair<LocalDate, LocalDate>?>(null) }

    val csvSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { ledgerLock.ownLaunchReturned(); csvTarget = it }
    val context = LocalContext.current.applicationContext

    WhenUnlocked(lock, csvTarget) { csvTarget = null; tasks.exportCsv(it, csvDates) }

    return FilePickers(saveCsv = { name, dates -> tasks.clear(); csvDates = dates; csvSaver.launchOwn(name, ledgerLock, context) })
}

/** 同 [rememberFilePickers]，给投资账本的导出：选的是哪一份和文件一起记着。 */
@Composable
fun rememberInvestPickers(tasks: InvestExportViewModel, lock: AppLockObserver, ledgerLock: LedgerLockObserver): InvestPickers {
    var target by rememberSaveable { mutableStateOf<Uri?>(null) }
    var kind by rememberSaveable { mutableStateOf(InvestExportKind.TRADES) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { ledgerLock.ownLaunchReturned(); target = it }
    val context = LocalContext.current.applicationContext

    WhenUnlocked(lock, target) { target = null; tasks.export(it, kind) }

    return InvestPickers(saveCsv = { chosen, name -> tasks.clear(); kind = chosen; saver.launchOwn(name, ledgerLock, context) })
}

/** 同 [rememberFilePickers]。放在不随账本重建的地方：整机恢复会把账本里的页面整个换掉。 */
@Composable
fun rememberBackupPickers(backup: AppBackupViewModel, lock: AppLockObserver, ledgerLock: LedgerLockObserver): BackupPickers {
    var backupTarget by rememberSaveable { mutableStateOf<Uri?>(null) }
    var restoreSource by rememberSaveable { mutableStateOf<Uri?>(null) }

    val backupSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { ledgerLock.ownLaunchReturned(); backupTarget = it }
    val backupOpener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { ledgerLock.ownLaunchReturned(); restoreSource = it }
    // 自动备份的文件夹（F21-8）：选好后长期记住读写授权，系统设置里能看到、能收回
    var autoFolder by rememberSaveable { mutableStateOf<Uri?>(null) }
    val folderChooser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { ledgerLock.ownLaunchReturned(); autoFolder = it }
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val take = { uri: String -> resolver.takePersistableUriPermission(Uri.parse(uri), FOLDER_ACCESS) }
    val release = { uri: String -> resolver.releasePersistableUriPermission(Uri.parse(uri), FOLDER_ACCESS) }

    WhenUnlocked(lock, backupTarget) { backupTarget = null; backup.writeBackup(it) }
    WhenUnlocked(lock, restoreSource) { restoreSource = null; backup.readBackup(it) }
    WhenUnlocked(lock, autoFolder) { autoFolder = null; backup.useAutoFolder(it.toString(), take, release) }

    return BackupPickers(
        saveBackup = { name -> backup.clear(); backupSaver.launchOwn(name, ledgerLock, context) },
        openBackup = { backup.clear(); backupOpener.launchOwn(arrayOf("application/json", "application/octet-stream", "text/plain"), ledgerLock, context) },
        chooseFolder = { backup.clear(); folderChooser.launchOwn(null, ledgerLock, context) },
        turnOffAuto = { backup.clear(); backup.turnOffAutoBackup(release) },
    )
}

/** 选好了文件（[uri] 不为空）、界面在前台并且没锁着时做 [act]。 */
@Composable
private fun WhenUnlocked(lock: AppLockObserver, uri: Uri?, act: (Uri) -> Unit) {
    val gate by lock.gate.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(gate, uri) {
        if (uri == null) return@LaunchedEffect
        lifecycle.withResumed {
            if (lock.gate.value == LockGate.Unlocked) act(uri)
        }
    }
}

/**
 * 打开 App 自己的系统界面：先告诉 [ledgerLock]（紧接着那一轮离开再回来不要账本密码），结果回调里收回。
 * 手机上没有能接这个请求的应用时也收回，并提示一句，不闪退。
 */
private fun <I> ManagedActivityResultLauncher<I, *>.launchOwn(input: I, ledgerLock: LedgerLockObserver, context: Context) {
    ledgerLock.markOwnLaunch()
    try {
        launch(input)
    } catch (e: ActivityNotFoundException) {
        ledgerLock.ownLaunchReturned()
        Toast.makeText(context, "手机上没有能用的文件管理", Toast.LENGTH_SHORT).show()
    }
}

private const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
