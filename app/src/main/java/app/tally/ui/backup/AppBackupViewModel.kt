package app.tally.ui.backup

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AppBackupValidation
import app.tally.core.backup.AppBackupValidator
import app.tally.core.backup.AutoBackupSettings
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupMessages
import app.tally.core.backup.BackupValidation
import app.tally.core.backup.BackupValidator
import app.tally.data.AppBackupFiles
import app.tally.data.AutoBackupFolder
import app.tally.data.AutoBackupRun
import app.tally.data.AutoBackupRunner
import app.tally.data.BackupTooLargeException
import app.tally.ledger.HubBackup
import app.tally.ledger.HubRestore
import app.tally.ledger.LedgerHub
import app.tally.ledger.RestorePreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 读好、检查过、等用户确认的备份，加上确认框要说的话。 */
data class PendingRestore(
    val decoded: AppBackupDecodeResult,
    val preview: RestorePreview,
    /** 旧版备份写进的那本现在还没有，要新建。 */
    val createsLedger: Boolean,
    /** 除了写进去的那本，手机上还有别的账本。 */
    val hasOtherLedgers: Boolean,
    /** 手机上有投资账本开着密码，这次恢复会把它们全清掉（F22-7）：确认框要写明。 */
    val clearsLedgerLocks: Boolean = false,
)

data class AppBackupState(
    val busy: Boolean = false,
    /** 备份页（和读不出账本的页面）上的一行提示：备份成没成、选的文件为什么不能用。 */
    val backupStatus: String? = null,
    val pending: PendingRestore? = null,
    /** 正在恢复：界面盖一层，什么都不能点。 */
    val restoring: Boolean = false,
    /** 恢复完的结果，弹一次。 */
    val result: String? = null,
    /** 选的备份加了密码，等用户输入：不为空时弹密码框。 */
    val askPasswordFor: Uri? = null,
    /** 密码框里的错误提示（上次输错了）。 */
    val passwordError: String? = null,
    /** 最近一次整机备份写成功的时间（毫秒）；从没备份过是 null（PRD F21）。备份页据此写“上次备份”那一行。 */
    val lastBackupAt: Long? = null,
    /** 已经读过一次 [lastBackupAt]：读到之前首页不出提醒（F21-6）。 */
    val lastBackupRead: Boolean = false,
    /** 自动备份的设置（F21-8～F21-12）：进备份页、选/换/关文件夹、自动备份做完后重新读。 */
    val autoBackup: AutoBackupSettings = AutoBackupSettings(),
    /** 自动备份文件夹在界面上显示的名字；没开时是 null。 */
    val autoFolderName: String? = null,
)

/**
 * 整机备份和恢复。全 App 一个，不跟着账本走：整机恢复后账本全换、账本里的页面整块重建，
 * 进行中的恢复不能被这次重建取消，结果提示也要留得住。锁屏盖住页面时同样不丢。
 */
class AppBackupViewModel(
    private val hub: LedgerHub,
    private val files: AppBackupFiles,
    /** 把记下的自动备份文件夹地址变成可读写的文件夹；null = 不做自动备份。 */
    autoFolder: ((String) -> AutoBackupFolder)? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(AppBackupState())
    val state: StateFlow<AppBackupState> = _state.asStateFlow()

    private val autoFolder = autoFolder
    private val autoRunner = autoFolder?.let { AutoBackupRunner(hub, it) }
    private val autoLock = Any()
    private var autoJob: Job? = null

    /**
     * 该自动备份就备份一次（PRD F21-10、F21-11）：打开 App、回到前台、刚选好文件夹时调用。在后台做，不设 [AppBackupState.busy]，
     * 手动备份的按钮照常能点。上一次还没做完时不另起一次，返回正在做的那次。正在恢复时什么都不做（不算失败）；
     * 没开自动备份时只读一下设置，不开账本。成功后直接更新“上次备份”，首页的提醒随之消失。
     * 返回这次（或正在做的那次）的任务，测试可以等它做完。
     */
    fun autoBackupIfDue(): Job = synchronized(autoLock) {
        autoJob?.takeIf { it.isActive }?.let { return it }
        val runner = autoRunner ?: return Job().apply { complete() }
        viewModelScope.launch(Dispatchers.IO) {
            if (_state.value.restoring) return@launch
            val run = try {
                runner.runIfDue()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 失败原因由 runner 记下；这里只是别让意外弄崩 App，下次触发再试
                return@launch
            }
            if (run is AutoBackupRun.Written) {
                _state.update { it.copy(lastBackupAt = hub.lastBackupAt(), lastBackupRead = hub.canManage) }
            }
            // 写成或失败了，备份页上“上次自动备份”那一行跟着变
            if (run !is AutoBackupRun.Off) readAutoSettings()
        }.also { autoJob = it }
    }

    /**
     * 用户在系统“选择文件夹”界面选好了 [uri]（F21-8、F21-12）：先 [take] 长期读写授权，拿不到就不开；
     * 记下文件夹（换文件夹时清掉上次自动备份时间和失败原因），旧文件夹的授权用 [release] 放掉，再马上试一次自动备份。
     */
    fun useAutoFolder(uri: String, take: (String) -> Unit, release: (String) -> Unit) {
        viewModelScope.launch {
            try {
                take(uri)
            } catch (e: SecurityException) {
                _state.update { it.copy(backupStatus = "没能拿到这个文件夹的权限，请换个文件夹再试") }
                return@launch
            }
            val old = hub.autoBackupSettings().folder
            hub.setAutoFolder(uri)
            if (old != null && old != uri) releaseQuietly(release, old)
            readAutoSettings()
            // 上一次（旧文件夹的）还在做就等它做完，再按新文件夹试一次
            autoJob?.join()
            autoBackupIfDue().join()
        }
    }

    /** 关掉自动备份（F21-12）：三项设置全清，文件夹授权用 [release] 放掉；已经写的文件不删。 */
    fun turnOffAutoBackup(release: (String) -> Unit) {
        viewModelScope.launch {
            val old = hub.autoBackupSettings().folder
            hub.disableAutoBackup()
            old?.let { releaseQuietly(release, it) }
            readAutoSettings()
        }
    }

    /** 授权本来就不在（系统里已经收回）不算错。 */
    private fun releaseQuietly(release: (String) -> Unit, uri: String) {
        try {
            release(uri)
        } catch (e: SecurityException) {
            // 已经没有这个授权了
        }
    }

    private suspend fun readAutoSettings() {
        val settings = hub.autoBackupSettings()
        val name = settings.folder?.let { folderName(it) }
        _state.update { it.copy(autoBackup = settings, autoFolderName = name) }
    }

    /** 文件夹的名字：问文件夹本身；问不到（没权限了等）就用地址里的最后一段。 */
    private suspend fun folderName(uri: String): String {
        val asked = withContext(Dispatchers.IO) {
            try {
                autoFolder?.invoke(uri)?.displayName()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        return asked?.takeIf { it.isNotBlank() } ?: fallbackFolderName(uri)
    }

    /** 清掉上次的提示和待确认的恢复（重新进入页面、重新选文件时）。进行中的恢复和它的结果不动。 */
    fun clear() = _state.update { it.copy(backupStatus = null, pending = null, askPasswordFor = null, passwordError = null) }

    /**
     * 重新读一遍“上次备份”的时间。进备份页、收支首页或投资总览出现时调用（F21-6、F21-7）；
     * ViewModel 创建时不读。备份写成功后在 [writeBackup] 里直接更新。
     * 没有登记库（单账本测试模式）时记不下备份时间，也就不知道该不该提醒：不算读到。
     */
    fun refreshLastBackup() {
        viewModelScope.launch {
            _state.update { it.copy(lastBackupAt = hub.lastBackupAt(), lastBackupRead = hub.canManage) }
            readAutoSettings()
        }
    }

    /** 下一次备份用的密码；null 或空 = 不加密。只放内存，写完文件就清掉。 */
    private var backupPassword: String? = null

    fun setBackupPassword(password: String?) {
        backupPassword = password?.takeIf { it.isNotEmpty() }
    }

    fun writeBackup(uri: Uri) = run {
        val password = backupPassword
        backupPassword = null
        val status = try {
            when (val r = files.backupTo(uri, password)) {
                is HubBackup.Ok -> if (password == null) "已备份到文件" else "已备份到文件（已加密，请记住密码，忘了就打不开）"
                is HubBackup.Failed -> {
                    val which = r.ledgerName?.let { "账本「$it」读不出来" } ?: "账本里的数据前后对不上"
                    "备份失败：$which，没有写出备份，手机里的数据没有改动"
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "备份失败：没能写入这个文件，请换个位置再试"
        }
        _state.update { it.copy(backupStatus = status, lastBackupAt = hub.lastBackupAt(), lastBackupRead = hub.canManage) }
    }

    fun readBackup(uri: Uri, password: String? = null) = run {
        try {
            val decoded = files.readFrom(uri, password)
            if (decoded == AppBackupDecodeResult.NeedsPassword || decoded == AppBackupDecodeResult.WrongPassword) {
                val error = if (decoded == AppBackupDecodeResult.WrongPassword) "密码不对，或文件已损坏" else null
                _state.update { it.copy(askPasswordFor = uri, passwordError = error, pending = null) }
                return@run
            }
            val problem = withContext(Dispatchers.Default) { problemWith(decoded) }
            if (problem != null) {
                _state.update { it.copy(backupStatus = problem, askPasswordFor = null, passwordError = null) }
            } else {
                val preview = hub.previewRestore(decoded)
                val names = hub.ledgerList.value.map { it.name }
                val target = preview.legacyTargetName
                val pending = PendingRestore(
                    decoded,
                    preview,
                    createsLedger = target != null && target !in names,
                    hasOtherLedgers = names.any { it != target },
                    // 整机恢复、旧版备份覆盖一本或新建一本，都会清掉全部账本密码（F22-7）
                    clearsLedgerLocks = hub.ledgerPins?.anyOn() == true &&
                        (decoded is AppBackupDecodeResult.Full || decoded is AppBackupDecodeResult.Legacy),
                )
                _state.update { it.copy(pending = pending, askPasswordFor = null, passwordError = null) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupTooLargeException) {
            _state.update { it.copy(backupStatus = "这个文件太大，读不了。请确认选的是备份文件") }
        } catch (e: Exception) {
            _state.update { it.copy(backupStatus = "没能读取这个文件") }
        }
    }

    /** 密码框点“确定”：用输入的密码再读一次选好的文件。 */
    fun submitPassword(password: String) {
        val uri = _state.value.askPasswordFor ?: return
        readBackup(uri, password)
    }

    fun cancelPassword() = _state.update { it.copy(askPasswordFor = null, passwordError = null) }

    /** 这个文件为什么不能恢复；能恢复返回 null。 */
    private fun problemWith(decoded: AppBackupDecodeResult): String? = when (decoded) {
        is AppBackupDecodeResult.Full ->
            if (AppBackupValidator.validate(decoded.backup) == AppBackupValidation.Ok) null else BackupMessages.INCONSISTENT
        is AppBackupDecodeResult.Legacy -> when (val v = BackupValidator.validate(decoded.snapshot)) {
            BackupValidation.Ok -> null
            is BackupValidation.Invalid -> BackupMessages.invalid(v.issue)
        }
        // 读的时候已经单独处理，走不到这里；留一句话免得万一漏了变成空白
        AppBackupDecodeResult.NeedsPassword, AppBackupDecodeResult.WrongPassword -> "没能读取这个文件"
        AppBackupDecodeResult.Corrupt -> BackupMessages.decode(BackupDecodeResult.Corrupt)
        AppBackupDecodeResult.NotTallyBackup -> BackupMessages.decode(BackupDecodeResult.NotTallyBackup)
        is AppBackupDecodeResult.NewerVersion -> BackupMessages.decode(BackupDecodeResult.NewerVersion(decoded.version))
        is AppBackupDecodeResult.UnsupportedVersion -> BackupMessages.decode(BackupDecodeResult.UnsupportedVersion(decoded.version))
    }

    fun cancelRestore() = _state.update { it.copy(pending = null) }

    fun dismissResult() = _state.update { it.copy(result = null) }

    /** 确认恢复。待确认的备份先拿走，连点两下也只恢复一次。补记周期账、重定闹钟由账本中心做。 */
    fun confirmRestore() {
        val pending = _state.value.pending ?: return
        _state.update { it.copy(pending = null, restoring = true, busy = true) }
        viewModelScope.launch {
            val message = try {
                restore(pending)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FAILED
            }
            _state.update { it.copy(restoring = false, busy = false, result = message) }
        }
    }

    private suspend fun restore(pending: PendingRestore): String {
        val (result, done) = when (val d = pending.decoded) {
            is AppBackupDecodeResult.Full -> hub.restoreAll(d.backup) to "已恢复 ${d.backup.ledgers.size} 本账本"
            is AppBackupDecodeResult.Legacy -> {
                val target = pending.preview.legacyTargetName
                val result = hub.restoreLegacy(d.snapshot)
                val current = hub.ledgerList.value.firstOrNull { it.id == hub.current.value.id }?.name
                // 写进的不是眼前这本时说清楚写到哪了
                val where = if (target != null && target != current) "到「$target」" else ""
                result to "已恢复 ${d.snapshot.entries.size} 笔账$where"
            }
            else -> return FAILED
        }
        return when (result) {
            HubRestore.Ok -> {
                catchUpWithoutAutomation()
                done
            }
            HubRestore.Invalid -> BackupMessages.INCONSISTENT
            HubRestore.Failed, HubRestore.Unsupported -> failure(pending)
        }
    }

    /** 旧版备份要写进的那本本来就读不出来时，照实说。 */
    private suspend fun failure(pending: PendingRestore): String {
        val target = pending.preview.legacyTargetName ?: return FAILED
        val id = hub.ledgerList.value.firstOrNull { it.name == target }?.id ?: return FAILED
        return if (hub.isDamaged(id)) "恢复失败：账本「$target」读不出来，旧版备份写不进去。现有数据没有改动" else FAILED
    }

    /** 没有周期账自动处理（没有安卓环境的单账本模式）时账本中心补记不了，这里就地补。 */
    private suspend fun catchUpWithoutAutomation() {
        if (hub.automation != null) return
        try {
            hub.eachCashbook { it.recurring.runCatchUp() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 账已经恢复好了；补记下次打开时还会再做
        }
    }

    private fun run(task: suspend () -> Unit) {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            task()
            _state.update { it.copy(busy = false) }
        }
    }

    private companion object {
        const val FAILED = "恢复失败，现有数据没有改动"
    }
}

/** 地址里最后一段去掉存储卷前缀，如 “primary:Tally备份” → “Tally备份”；什么都没有时给一句通用的。 */
internal fun fallbackFolderName(uri: String): String {
    val last = java.net.URLDecoder.decode(uri.substringAfterLast('/'), "UTF-8").substringAfterLast(':')
    return last.ifBlank { "已选的文件夹" }
}
