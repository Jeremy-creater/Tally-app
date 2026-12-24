package app.tally.data

import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupRules
import app.tally.ledger.HubBackup
import app.tally.ledger.LedgerHub
import java.io.FileNotFoundException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一次自动备份的结果。 */
sealed interface AutoBackupRun {
    /** 没开自动备份。 */
    data object Off : AutoBackupRun

    /** 今天已经备份过。 */
    data object NotDue : AutoBackupRun

    /** 写成了 [fileName]；[deleted] 是删掉的旧自动备份（删不掉的不在里面）。 */
    data class Written(val fileName: String, val deleted: Set<String>) : AutoBackupRun

    data class Failed(val reason: AutoBackupFailure) : AutoBackupRun
}

/**
 * 自动备份一次（PRD F21-8～F21-12）：开着且今天还没备份过时，把全部账本写成文件夹里的 `tally-auto-日期.json`，
 * 内容和手动不加密备份一模一样；写成功后只留最近 7 份自动备份，记下时间。失败时记下原因，原有文件一个不动。
 * [folderFor] 把记下的文件夹地址变成可读写的文件夹（正式用 [DocumentsAutoBackupFolder]）。
 */
class AutoBackupRunner(
    private val hub: LedgerHub,
    private val folderFor: (String) -> AutoBackupFolder,
) {
    suspend fun runIfDue(now: Long = hub.clock()): AutoBackupRun {
        val settings = hub.autoBackupSettings()
        val uri = settings.folder ?: return AutoBackupRun.Off
        if (!AutoBackupRules.isDue(settings.lastAt, now, hub.zone)) return AutoBackupRun.NotDue

        // 先读账本：读不出来就不碰文件夹
        val text = when (val result = hub.backupAll()) {
            is HubBackup.Failed -> return fail(now, uri, result.ledgerName?.let { AutoBackupFailure.Ledger(it) } ?: AutoBackupFailure.Write)
            is HubBackup.Ok -> AppBackupFiles.encodeChecked(result.backup) ?: return fail(now, uri, AutoBackupFailure.Write)
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val name = AutoBackupRules.fileName(Instant.ofEpochMilli(now).atZone(hub.zone).toLocalDate())

        val outcome: Pair<AutoBackupFailure?, Set<String>> = withContext(Dispatchers.IO) {
            val folder: AutoBackupFolder
            val before: List<String>
            try {
                folder = folderFor(uri)
                before = folder.list()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withContext AutoBackupFailure.Folder to emptySet()
            }
            try {
                folder.write(name, bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = if (e.isFolderProblem()) AutoBackupFailure.Folder else AutoBackupFailure.Write
                // 半个文件恢复不了还容易被当成备份：删掉。文件夹打不开时只删我们刚建的（原来没有这个名字），原有的不碰
                if (reason == AutoBackupFailure.Write || name !in before) runCatching { folder.delete(name) }
                return@withContext reason to emptySet()
            }
            // 删旧文件：每个只试一次，删不掉的跳过，不影响这次算成功
            val deleted = AutoBackupRules.toDelete(before + name, name).filterTo(LinkedHashSet()) { old ->
                try {
                    folder.delete(old)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            null to deleted
        }
        val failure = outcome.first
        if (failure != null) return fail(now, uri, failure)
        // 只在文件夹还是这次写的那个时才记到它名下（途中换了文件夹的话，结果不属于新文件夹）
        hub.markAutoBackedUp(now, expectedFolder = uri)
        return AutoBackupRun.Written(name, outcome.second)
    }

    private suspend fun fail(now: Long, uri: String, reason: AutoBackupFailure): AutoBackupRun {
        hub.markAutoFailed(now, reason, expectedFolder = uri)
        return AutoBackupRun.Failed(reason)
    }

    /** 文件夹没了、授权被收回。 */
    private fun Exception.isFolderProblem(): Boolean = this is SecurityException || this is FileNotFoundException
}
