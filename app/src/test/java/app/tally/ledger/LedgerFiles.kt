package app.tally.ledger

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.TallyDatabase
import app.tally.data.meta.MetaDatabase
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 真实文件测试共用（假数据）：库文件在 App 的 databases 目录，测试前后全部删掉。
 * 读写一律用原始 SQL 直接开文件，不经过要测的代码。
 */
class LedgerFiles(private val context: Context) {
    val hasher = PinHasher(1000)
    var boot = BootTime("1", 10_000)
    var now = UiFixture.now
    private val opened = mutableListOf<LedgerHub>()

    fun path(name: String): File = context.getDatabasePath(name)

    fun exists(name: String): Boolean = path(name).isFile

    /** 关掉测试打开的 hub，删掉所有库文件（含 -wal/-shm/-journal），还原容器。 */
    fun cleanUp() {
        opened.forEach { close(it) }
        opened.clear()
        AppContainer.install(null)
        if (path(META).isDirectory) path(META).deleteRecursively()
        val ledgers = path(META).parentFile?.list().orEmpty().filter { it.startsWith("ledger_") && it.endsWith(".db") }
        (listOf(META, TALLY) + ledgers).forEach { context.deleteDatabase(it) }
    }

    /** 像正式运行一样启动一次（测试用的时钟、时区、哈希和开机时钟），装成全局容器。 */
    fun start(): AppContainer {
        val hub = LedgerHub.open(
            context,
            clock = { now },
            zone = UiFixture.zone,
            pinHasher = hasher,
            alarmZone = { UiFixture.zone },
            bootClock = { boot },
        )
        opened += hub
        return AppContainer(hub).also { AppContainer.install(it) }
    }

    /** 关掉这次启动（像进程结束）。 */
    fun stop(container: AppContainer) {
        close(container.hub)
        opened.remove(container.hub)
        AppContainer.install(null)
    }

    /** 整机恢复完会在后台补记（它会打开账本库）：等它做完再关，不然关着关着又建出库文件。 */
    private fun close(hub: LedgerHub) {
        runBlocking { withTimeoutOrNull(10_000) { hub.automation?.awaitIdle() } }
        hub.close()
    }

    /** 记下 [AppContainer.get] 开的 hub，测试结束时关掉。 */
    fun track(container: AppContainer): AppContainer = container.also { opened += it.hub }

    /** 用生产的构建方式建一个 tally.db 文件，往里写点东西，然后关掉。 */
    suspend fun <T> withTally(block: suspend (TallyDatabase) -> T): T {
        val db = TallyDatabase.builder(context).build()
        try {
            return block(db)
        } finally {
            db.close()
        }
    }

    fun <T> raw(name: String, block: (SQLiteDatabase) -> T): T {
        val db = SQLiteDatabase.openDatabase(path(name).path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            return block(db)
        } finally {
            db.close()
        }
    }

    /** setting 表的全部行（key 排序）。 */
    fun settings(name: String): List<Pair<String, String>> = raw(name) { db ->
        db.rawQuery("SELECT `key`, value FROM setting ORDER BY `key`", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
    }

    fun lockRows(name: String): List<Pair<String, String>> = settings(name).filter { it.first.startsWith("lock.") }

    fun setting(name: String, key: String): String? = settings(name).firstOrNull { it.first == key }?.second

    fun put(name: String, key: String, value: String) = raw(name) { db ->
        db.execSQL("INSERT OR REPLACE INTO setting (`key`, value) VALUES (?, ?)", arrayOf(key, value))
    }

    fun userVersion(name: String): Int = raw(name) { db -> db.version }

    fun ledgerIds(): List<Long> = raw(MetaDatabase.FILE_NAME) { db ->
        db.rawQuery("SELECT id FROM ledger ORDER BY sortOrder, id", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
    }

    /** 表里有几行。 */
    fun count(name: String, table: String): Int = raw(name) { db ->
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> c.moveToNext(); c.getInt(0) }
    }

    /** databases 目录里的全部文件名（排序）。 */
    fun listing(): List<String> = path(META).parentFile?.list().orEmpty().sorted()

    /** 磁盘上有库文件的账本 id：`ledger_<id>.db`，外加 tally.db 在时的 1。 */
    fun fileIds(): Set<Long> {
        val ledgers = listing().mapNotNull { LEDGER_FILE.matchEntire(it)?.groupValues?.get(1)?.toLong() }
        return (ledgers + if (exists(TALLY)) listOf(1L) else emptyList()).toSet()
    }

    /** 登记表里的 名字（含正在删的行），按排序。 */
    fun ledgerNames(): List<String> = raw(MetaDatabase.FILE_NAME) { db ->
        db.rawQuery("SELECT name FROM ledger ORDER BY sortOrder, id", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    /** 登记表的排序号（含正在删的行），从小到大。 */
    fun sortOrders(): List<Int> = raw(MetaDatabase.FILE_NAME) { db ->
        db.rawQuery("SELECT sortOrder FROM ledger ORDER BY sortOrder", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getInt(0)) }
        }
    }

    /**
     * 库里全部表的全部行（表名排序，每张表按全部列排序），用来比较“一点没变”。
     * 不含 Room 和 SQLite 自己的表（room_master_table、android_metadata、sqlite_sequence）。
     */
    fun dump(name: String): List<String> = raw(name) { db ->
        val tables = db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT IN " +
                "('room_master_table', 'android_metadata', 'sqlite_sequence') ORDER BY name",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        tables.flatMap { table ->
            db.rawQuery("SELECT * FROM `$table`", null).use { c ->
                val rows = buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { c.getString(it) ?: "null" })
                }
                rows.sorted().map { "$table: $it" }
            }
        }
    }

    /** entry 表的备注（排序）。 */
    fun notes(name: String): List<String> = raw(name) { db ->
        db.rawQuery("SELECT note FROM entry ORDER BY note", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    /** entry 表的人民币金额（分，排序）。 */
    fun cents(name: String): List<Long> = raw(name) { db ->
        db.rawQuery("SELECT cnyCents FROM entry ORDER BY cnyCents", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
    }

    /** 登记表的每一行 “名字|类型|颜色|图标”（含正在删的行），按排序。 */
    fun ledgerRows(): List<String> = raw(MetaDatabase.FILE_NAME) { db ->
        db.rawQuery("SELECT name, type, color, icon FROM ledger ORDER BY sortOrder, id", null).use { c ->
            buildList { while (c.moveToNext()) add((0 until 4).joinToString("|") { c.getString(it) }) }
        }
    }

    companion object {
        private val LEDGER_FILE = Regex("""ledger_(\d+)\.db""")
        const val META = MetaDatabase.FILE_NAME
        const val TALLY = TallyDatabase.FILE_NAME
        const val MARKER = "meta.lockMigrated"
    }
}
