package app.tally.data

import android.content.ContentResolver
import android.net.Uri
import app.tally.core.backup.AppBackup
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.backup.AppBackupValidation
import app.tally.core.backup.AppBackupValidator
import app.tally.ledger.HubBackup
import app.tally.ledger.LedgerHub
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 整机备份的读写文件。默认是明文 JSON；给了密码就加密（PRD F17）。由用户在系统的“保存/打开文件”界面选位置。 */
class BackupTooLargeException : IOException("backup file too large")

class AppBackupFiles(
    private val hub: LedgerHub,
    private val resolver: ContentResolver,
    // 没有默认值：漏接了编译就过不去
    private val discard: (Uri) -> Unit,
) {
    /**
     * 备份全部账本写到 [uri]。写之前先把编码结果解码、校验一遍：只有读得回来、和原样一致、能恢复的内容才落盘。
     * 给了 [password] 就加密后再写，同样先解密回读校验。
     * 返回 [HubBackup.Failed] 时文件一个字节都没动。打不开文件时抛 [IOException]。
     */
    suspend fun backupTo(uri: Uri, password: String? = null): HubBackup {
        val result = hub.backupAll()
        if (result !is HubBackup.Ok) {
            discardIfEmpty(uri)
            return result
        }
        val text = encodeChecked(result.backup, password)
        if (text == null) {
            discardIfEmpty(uri)
            return HubBackup.Failed(null)
        }
        withContext(Dispatchers.IO) {
            // "wt"：覆盖旧文件不留尾巴
            val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
            try {
                out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            } catch (e: Throwable) {
                // 写到一半失败：半个文件恢复不了，还容易被当成备份，删掉。删不掉也照常报失败
                runCatching { discard(uri) }
                throw e
            }
        }
        // 文件写成功了才记时间（F21-1）；记不下来不影响这次备份算成功
        try {
            hub.markBackedUp()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        return result
    }

    /** 一个字节都没写就失败时：只删空文件（系统刚建的那个），本来有内容的文件不碰。 */
    private suspend fun discardIfEmpty(uri: Uri) = withContext(Dispatchers.IO) {
        runCatching {
            if (resolver.openInputStream(uri)?.use { it.read() } == -1) discard(uri)
        }
    }

    /** [backupTo]，只说成没成。 */
    suspend fun writeTo(uri: Uri, password: String? = null): Boolean = backupTo(uri, password) is HubBackup.Ok

    /**
     * 读 [uri] 里的备份文件（任意版本）。打不开文件时抛 [IOException]，大到内存放不下时抛 [BackupTooLargeException]。
     * 备份是一个 JSON 对象：开头不是“{”的（比如错选了视频）不用整个读进来。
     */
    suspend fun readFrom(uri: Uri, password: String? = null): AppBackupDecodeResult {
        try {
            val text = withContext(Dispatchers.IO) {
                val input = resolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
                input.use { readText(it) }
            }
            return withContext(Dispatchers.Default) { AppBackupCodec.decode(text, password) }
        } catch (e: OutOfMemoryError) {
            throw BackupTooLargeException()
        }
    }

    /** 开头是“{”的整个读；不是的只读开头一段，够说清它为什么不能用。 */
    private fun readText(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < MAX_PREAMBLE) {
            val b = input.read()
            if (b == -1) break
            bytes.write(b)
            if (b !in SKIPPED) break
        }
        val last = bytes.toByteArray().lastOrNull()?.toInt()
        if (last == '{'.code) {
            bytes.write(input.readBytes())
        } else {
            val buffer = ByteArray(8192)
            while (bytes.size() < NOT_AN_OBJECT_LIMIT) {
                val n = input.read(buffer)
                if (n == -1) break
                bytes.write(buffer, 0, n)
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    companion object {
        /**
         * 把 [backup] 编码成备份文件的文字（给了 [password] 就加密），再解码回读校验一遍：
         * 读得回来、和原样一致、能通过恢复前的检查才返回文字，否则 null。手动备份和自动备份共用这一步，写出的内容一模一样。
         * 编码和校验在后台线程做：记录很多时不卡界面。
         */
        suspend fun encodeChecked(backup: AppBackup, password: String? = null): String? = withContext(Dispatchers.Default) {
            val text = if (password == null) AppBackupCodec.encode(backup) else AppBackupCodec.encodeEncrypted(backup, password)
            val decoded = AppBackupCodec.decode(text, password)
            val readable = decoded is AppBackupDecodeResult.Full && decoded.backup == backup &&
                AppBackupValidator.validate(decoded.backup) == AppBackupValidation.Ok
            if (readable) text else null
        }

        /** 开头允许的空白和 UTF-8 文件头标记。 */
        private val SKIPPED = setOf(' '.code, '\t'.code, '\r'.code, '\n'.code, 0xEF, 0xBB, 0xBF)
        private const val MAX_PREAMBLE = 1024
        private const val NOT_AN_OBJECT_LIMIT = 64 * 1024
    }
}
