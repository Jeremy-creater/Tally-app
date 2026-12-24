package app.tally.data

/**
 * 自动备份写入的那个文件夹（PRD F21-8～F21-12）。正式用 [DocumentsAutoBackupFolder]（用户在系统里选的文件夹），
 * 测试用临时目录。方法都是阻塞的 I/O，调用方放到后台线程。
 */
interface AutoBackupFolder {
    /** 文件夹里全部文件名。文件夹没了或没权限时抛 [java.io.FileNotFoundException] 或 [SecurityException]。 */
    fun list(): List<String>

    /**
     * 把 [bytes] 写成名为 [name] 的文件：已有同名文件就覆盖它（用 "wt" 打开，不另建——系统会把另建的起名成 “x (1).json”），
     * 没有才新建。文件夹没了或没权限抛 [java.io.FileNotFoundException] / [SecurityException]；写不进（空间不够等）抛 [java.io.IOException]。
     */
    fun write(name: String, bytes: ByteArray)

    /** 删掉名为 [name] 的文件；本来就没有不算错。删不掉时抛异常。 */
    fun delete(name: String)

    /** 文件夹在系统里显示的名字；读不到时 null。 */
    fun displayName(): String?
}
