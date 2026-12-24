package app.tally.ledger

import app.tally.data.AutoBackupFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 测试用的自动备份文件夹：一个临时目录，代替系统的“选择文件夹”（SAF）。可以叫它在列文件、新建、写到一半、删除时失败。
 * 和 SAF 一样：对已有的名字“新建”会得到 “名字 (1).json”，所以只有“找到同名文件再覆盖”才不会多出文件。
 */
class TempDirAutoBackupFolder(val dir: File) : AutoBackupFolder {
    /** 列文件时抛出的异常。 */
    var failList: (() -> Throwable)? = null

    /** 新建文件（还没写任何字节）时抛出的异常。 */
    var failCreate: (() -> Throwable)? = null

    /** 写够这么多字节后抛 IOException("ENOSPC")，半个文件留在目录里。 */
    var halfWriteAfter: Int? = null

    /** 第几次删除（从 0 数）抛 IOException；文件不删。 */
    var failDeleteAttempt: Int? = null

    /** 删这些名字时抛 IOException；文件不删。 */
    var failDeleteNames: Set<String> = emptySet()

    /** 写的时候、写任何字节之前要做的事（比如中途换文件夹）。 */
    var duringWrite: (() -> Unit)? = null

    /** 被碰任何一下就让测试失败（用 Error，调用方的 catch Exception 吞不掉）。 */
    var forbidden = false

    /** 每次 write 的名字（按顺序）。 */
    val writeLog = mutableListOf<String>()

    /** 每次 delete 的名字（按顺序，含失败的）。 */
    val deleteLog = mutableListOf<String>()

    init {
        dir.mkdirs()
    }

    private fun guard() {
        if (forbidden) throw AssertionError("the folder must not be touched")
    }

    override fun list(): List<String> {
        guard()
        failList?.let { throw it() }
        if (!dir.isDirectory) throw java.io.FileNotFoundException(dir.path)
        return dir.list().orEmpty().sorted()
    }

    /** SAF 的新建：名字被占了就加 “ (1)”、“ (2)”…… */
    private fun create(name: String): File {
        failCreate?.let { throw it() }
        var file = File(dir, name)
        var n = 1
        while (file.exists()) {
            file = File(dir, name.substringBeforeLast(".json") + " ($n).json")
            n++
        }
        if (!file.createNewFile()) throw IOException("cannot create $name")
        return file
    }

    override fun write(name: String, bytes: ByteArray) {
        guard()
        writeLog += name
        val existing = File(dir, name).takeIf { it.isFile }
        val file = existing ?: create(name)
        duringWrite?.invoke()
        // 覆盖时清空旧内容（相当于 "wt"）
        FileOutputStream(file, false).use { out ->
            val limit = halfWriteAfter
            if (limit != null) {
                out.write(bytes, 0, minOf(limit, bytes.size))
                out.flush()
                throw IOException("ENOSPC")
            }
            out.write(bytes)
        }
    }

    override fun delete(name: String) {
        guard()
        val attempt = deleteLog.size
        deleteLog += name
        if (attempt == failDeleteAttempt || name in failDeleteNames) throw IOException("cannot delete $name")
        File(dir, name).delete()
    }

    override fun displayName(): String = dir.name

    /** 目录里每个文件的名字 → 内容（排序），用来比较“一点没变”。 */
    fun contents(): Map<String, List<Byte>> =
        dir.listFiles().orEmpty().sortedBy { it.name }.associate { it.name to it.readBytes().toList() }

    fun names(): List<String> = dir.list().orEmpty().sorted()

    fun put(name: String, text: String) = File(dir, name).writeText(text)

    fun file(name: String): File = File(dir, name)
}
