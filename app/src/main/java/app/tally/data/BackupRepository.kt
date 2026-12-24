package app.tally.data

import android.content.ContentResolver
import android.database.SQLException
import android.net.Uri
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupIssue
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.BackupValidation
import app.tally.core.backup.BackupValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** 恢复的结果。除 [Ok] 外，数据库一行都没改。 */
sealed interface RestoreResult {
    data object Ok : RestoreResult

    /** 备份内容前后对不上（检查没通过），没有动数据库。 */
    data class Invalid(val issue: BackupIssue) : RestoreResult

    /** 数据库拒绝了写入（理论上检查已拦住），整次恢复已撤销。 */
    data object Failed : RestoreResult
}

/**
 * 单本账本的第 5 版备份和恢复。界面从 M8 起走整机备份（[AppBackupFiles] 和账本中心），这里的读写文件和恢复只剩测试在用
 * （用它造旧版文件、比对内容）。备份 = 分类、标签、账目、标签标记、分类预算、周期账、商户设置、待确认的账和设置（含总预算），id 原样保留。
 * 不含应用锁（`lock.*`）和自动记账开关（`auto.*`）的设置，也不含没认出的通知原文。
 * 恢复 = 先检查（[BackupValidator]），通过后在一个事务里清空再按备份原样写入：要么全成，要么一行不变。
 * 这台手机的应用锁、自动记账开关、没认出的通知和处理过的通知身份恢复前后都在，文件里即使有 `lock.*`、`auto.*` 也不导入。
 * 备份里待确认账的身份也记成处理过，系统再送来同一条通知不会多出一笔。
 * 文件是明文 JSON（不加密），由用户在系统的“保存/打开文件”界面选位置，不需要存储权限。
 */
class BackupRepository(
    private val db: TallyDatabase,
    private val resolver: ContentResolver,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onRulesChanged: suspend () -> Unit = {},
) {
    suspend fun snapshot(): BackupSnapshot = db.readCashbook(clock())

    suspend fun restore(snapshot: BackupSnapshot): RestoreResult {
        when (val v = BackupValidator.validate(snapshot)) {
            is BackupValidation.Invalid -> return RestoreResult.Invalid(v.issue)
            BackupValidation.Ok -> Unit
        }
        try {
            db.replaceCashbook(snapshot)
        } catch (e: SQLException) {
            return RestoreResult.Failed
        }
        onRulesChanged()
        return RestoreResult.Ok
    }

    /** 把现在的整库备份写到 [uri]（"wt"：覆盖旧文件不留尾巴）。打不开文件时抛 [IOException]。 */
    suspend fun writeTo(uri: Uri) {
        val bytes = BackupCodec.encode(snapshot()).toByteArray(Charsets.UTF_8)
        withContext(Dispatchers.IO) {
            val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
            out.use { it.write(bytes) }
        }
    }

    /** 读 [uri] 里的备份文件。打不开文件时抛 [IOException]。 */
    suspend fun readFrom(uri: Uri): BackupDecodeResult {
        val text = withContext(Dispatchers.IO) {
            val input = resolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
            input.use { it.readBytes().toString(Charsets.UTF_8) }
        }
        return BackupCodec.decode(text)
    }

    companion object {
        const val LOCK_PREFIX = "lock."
    }
}
