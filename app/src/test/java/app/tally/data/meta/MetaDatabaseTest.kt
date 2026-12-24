package app.tally.data.meta

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.TallyDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** meta.db：首次建库只写一本“生活账本”；再打开不重写；结构文件、升级、来自更新版本的文件。 */
@RunWith(AndroidJUnit4::class)
class MetaDatabaseTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "meta-database-test.db"
    private val opened = mutableListOf<MetaDatabase>()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MetaDatabase::class.java)

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(name)
        context.deleteDatabase(MetaDatabase.FILE_NAME)
    }

    private fun openFile(): MetaDatabase = MetaDatabase.builder(context, name).build().also { opened += it }

    private val seedRow = listOf<Any>(1L, "生活账本", "CASHBOOK", LedgerPalette.colors[0].key, "book", 0)

    // M6-3.01
    @Test
    fun `M6-3_01 a fresh meta has exactly one ledger, 生活账本 id 1`() {
        val db = MetaDatabase.builder(context, name = null).build().also { opened += it }
        assertEquals(listOf(seedRow), ledgerRows(db))
    }

    // M6-3.02
    @Test
    fun `M6-3_02 reopening never reseeds`(): Unit = runBlocking {
        val first = openFile()
        val registry = LedgerRegistry(first)
        assertEquals(app.tally.core.ledger.LedgerNameResult.Ok("家"), registry.rename(1, "家"))
        assertEquals(
            LedgerCreateResult.Created(2),
            registry.create(LedgerType.CASHBOOK, "B", "book", LedgerPalette.colors[1].key),
        )
        val expected = ledgerRows(first)
        assertEquals(listOf("家", "B"), expected.map { it[1] })
        first.close()
        repeat(3) { round ->
            val again = openFile()
            assertEquals("round $round", expected, ledgerRows(again))
            again.close()
        }
    }

    private fun SupportSQLiteDatabase.ledger(id: Long, ledgerName: String, type: String, color: String, icon: String, sortOrder: Int) =
        execSQL(
            "INSERT INTO ledger (id, name, type, color, icon, sortOrder, deleting) VALUES (?, ?, ?, ?, ?, ?, 0)",
            arrayOf<Any?>(id, ledgerName, type, color, icon, sortOrder),
        )

    // M6-3.04：以后每次给 meta.db 加版本，都照这个样子加一个“从第 N 版打开”的测试。
    @Test
    fun `M6-3_04 a v1 file with data opens with every row intact`(): Unit = runBlocking {
        val v1 = helper.createDatabase(name, 1)
        v1.ledger(1, "生活账本", "CASHBOOK", LedgerPalette.colors[0].key, "book", 0)
        v1.ledger(2, "投资", "INVESTMENT", LedgerPalette.colors[3].key, "chart", 2)
        v1.ledger(5, "旅行", "CASHBOOK", LedgerPalette.colors[6].key, "book", 1)
        v1.execSQL("INSERT INTO setting VALUES ('target.ledgerId', '5')")
        v1.execSQL("INSERT INTO setting VALUES ('lock.pinHash', 'fake-hash')")
        v1.execSQL("INSERT INTO setting VALUES ('meta.lockMigrated', '1')")
        v1.execSQL("UPDATE sqlite_sequence SET seq = 7 WHERE name = 'ledger'")
        val before = dump(v1)
        assertEquals(listOf(listOf("name=ledger", "seq=7")), before.getValue("sqlite_sequence"))
        v1.close()

        val db = openFile()
        assertEquals(1, db.openHelper.readableDatabase.version)
        assertEquals(before, dump(db))
        val created = LedgerRegistry(db).create(LedgerType.CASHBOOK, "新的", "book", LedgerPalette.colors[1].key)
        assertEquals(LedgerCreateResult.Created(8), created)
    }

    // M6-3.05
    @Test
    fun `M6-3_05 a meta file from a newer version fails loudly and keeps its data`() {
        val v = helper.createDatabase(name, 1)
        v.ledger(1, "生活账本", "CASHBOOK", LedgerPalette.colors[0].key, "book", 0)
        v.ledger(2, "未来的账本", "CASHBOOK", LedgerPalette.colors[1].key, "book", 1)
        v.execSQL("PRAGMA user_version = 2")
        v.close()
        val path = context.getDatabasePath(name).path
        fun rawLedgers() = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            raw.rawQuery("SELECT id, name FROM ledger ORDER BY id", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) }
            }
        }
        val before = rawLedgers()
        assertEquals(listOf(1L to "生活账本", 2L to "未来的账本"), before)

        val db = openFile()
        try {
            db.openHelper.writableDatabase
            fail("opening a newer meta file must fail, not wipe it")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().isNotEmpty())
        }
        db.close()
        assertEquals(before, rawLedgers())
    }

    // M6-3.06
    @Test
    fun `M6-3_06 meta db lives in the app's database directory`() {
        val db = MetaDatabase.open(context).also { opened += it }
        db.openHelper.writableDatabase
        val file = context.getDatabasePath("meta.db")
        assertTrue("${file.path} missing", file.exists())
        assertEquals(context.getDatabasePath(TallyDatabase.FILE_NAME).parentFile, file.parentFile)
        assertEquals(listOf(seedRow), ledgerRows(db))
    }
}
