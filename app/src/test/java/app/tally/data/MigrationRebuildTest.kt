package app.tally.data

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.kotest.property.Arb
import io.kotest.property.RandomSource
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 8→9 和 10→11 两段升级脚本改成“建新表 → 拷数据（照旧乘 1e6 / 乘 100）→ 带上自增计数 → 删旧表 → 新表改名 → 建索引”，
 * 只用安卓 10（SQLite 3.22）认识的语句。这里验：结果和全新建的库结构一样、每一行按规则换算、自增编号不回头、
 * 没有剩下临时表。全部假数据。
 */
@RunWith(AndroidJUnit4::class)
class MigrationRebuildTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-rebuild-test.db"
    private val other = "migration-rebuild-fresh.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @Before
    fun clean() {
        context.deleteDatabase(name)
        context.deleteDatabase(other)
    }

    @After
    fun tearDown() = clean()

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<String> = db.query(sql).use { c ->
        buildList {
            while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { if (c.isNull(it)) "null" else c.getString(it) })
        }
    }

    private fun long(db: SupportSQLiteDatabase, sql: String): Long = db.query(sql).use { c ->
        c.moveToNext()
        c.getLong(0)
    }

    private fun migrate(to: Int): SupportSQLiteDatabase = helper.runMigrationsAndValidate(name, to, true, *Migrations.ALL)

    /**
     * 建表语句比对用：空白合成一个空格，去掉 IF NOT EXISTS，标识符的引号（反引号或双引号）去掉。
     * 表改名后 SQLite 会把语句里的表名改写成双引号的形式，这只是写法不同，结构一样。
     */
    private fun norm(sql: String): String =
        sql.replace(Regex("\\s+"), " ").replace(" IF NOT EXISTS", "").replace("`", "").replace("\"", "").trim()

    /** [tables] 上的表和索引：类型|名字|所属表|建表语句（比对形式）。 */
    private fun schemaOf(db: SupportSQLiteDatabase, vararg tables: String): List<String> = db.query(
        "SELECT type, name, tbl_name, sql FROM sqlite_master WHERE tbl_name IN (${tables.joinToString { "'$it'" }}) ORDER BY type, name",
    ).use { c ->
        buildList {
            while (c.moveToNext()) add("${c.getString(0)}|${c.getString(1)}|${c.getString(2)}|${if (c.isNull(3)) "null" else norm(c.getString(3))}")
        }
    }

    /** 库里所有我们自己的表和索引的名字（不含 SQLite / 安卓 / Room 自带的）。 */
    private fun objectNames(db: SupportSQLiteDatabase): List<String> = rows(
        db,
        "SELECT type || ':' || name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' " +
            "AND name NOT IN ('android_metadata', 'room_master_table') ORDER BY type, name",
    )

    private fun foreignKeys(db: SupportSQLiteDatabase, table: String): List<String> = rows(
        db,
        "SELECT \"table\", \"from\", \"to\", on_update, on_delete, \"match\" FROM pragma_foreign_key_list('$table') ORDER BY id, seq",
    )

    private fun seqRows(db: SupportSQLiteDatabase): List<String> = rows(db, "SELECT name, seq FROM sqlite_sequence ORDER BY name")

    /** 每张表在 sqlite_sequence 里正好一行，而且没有任何临时表（…_new）的行。 */
    private fun assertOneSequenceRow(db: SupportSQLiteDatabase, table: String) {
        assertEquals("$table 的自增计数行数：${seqRows(db)}", 1L, long(db, "SELECT count(*) FROM sqlite_sequence WHERE name = '$table'"))
        assertEquals("剩下临时表的自增计数：${seqRows(db)}", 0L, long(db, "SELECT count(*) FROM sqlite_sequence WHERE name LIKE '%\\_new' ESCAPE '\\'"))
    }

    private fun SupportSQLiteDatabase.exchangeV8(id: Long?, toMinor: Long) = execSQL(
        "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toMinor, channel, note) VALUES (?, 1796081400000, 'CNY', 100, 'USD', ?, '', '')",
        arrayOf<Any?>(id, toMinor),
    )

    private fun SupportSQLiteDatabase.securities(n: Int) {
        execSQL("INSERT INTO invest_market (id, name) VALUES (1, '假市场')")
        execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '假组合', 'CNY', NULL, 0, NULL)")
        for (i in 1..n) {
            execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES ($i, 1, 1, '假证券$i', NULL, $i)")
        }
    }

    private fun SupportSQLiteDatabase.tradeV10(id: Long?, security: Long, priceE6: Long) = execSQL(
        "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) VALUES (?, ?, 'BUY', 1796081400000, 100000000, ?, 5, 100, '假')",
        arrayOf<Any?>(id, security, priceE6),
    )

    private fun SupportSQLiteDatabase.priceV10(id: Long?, security: Long, priceE6: Long) = execSQL(
        "INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES (?, ?, ?, 1796081400000)",
        arrayOf<Any?>(id, security, priceE6),
    )

    private val rs = RandomSource.seeded(20261221L)

    private fun <T> Arb<T>.draw(n: Int): List<T> = samples(rs).map { it.value }.take(n).toList()

    private val tricky = Arb.list(Arb.element("", "'", "\"", "🍜", "|", "\n", "假的", "a", "%_\\", ","), 0..5).map { it.joinToString("") }

    // ---------- 8 → 9：invest_exchange ----------

    // 2.A1
    @Test
    fun `8 to 9 the exchange table and index equal a fresh version 9 database and nothing is left over`() {
        helper.createDatabase(name, 8).apply {
            exchangeV8(1, 72_000)
            exchangeV8(2, 361_250)
            close()
        }
        val migrated = migrate(9)
        val fresh = helper.createDatabase(other, 9)
        assertEquals(schemaOf(fresh, "invest_exchange"), schemaOf(migrated, "invest_exchange"))
        assertEquals(2, schemaOf(migrated, "invest_exchange").size) // 表 + 索引，确认真的比到了
        assertEquals(objectNames(fresh), objectNames(migrated))
        assertEquals(emptyList<String>(), rows(migrated, "PRAGMA foreign_key_check"))
        fresh.close()
        migrated.close()
    }

    // 2.A2
    @Test
    fun `8 to 9 every generated exchange row maps by the 1e6 rule and nothing else changes`() {
        val ids = generateSequence(1L) { it + 1 }.filter { it % 7 != 0L }.take(120).toList()
        val edges = listOf(0L, 1L, 999_999L, 9_000_000_000_000L, 9_000_000_000_001L, Long.MAX_VALUE)
        val toMinors = edges + Arb.long(0L..10_000_000_000_000L).draw(ids.size - edges.size)
        val fromMinors = Arb.long().draw(ids.size)
        val times = Arb.long().draw(ids.size)
        val channels = tricky.draw(ids.size)
        val notes = tricky.draw(ids.size)
        val currencies = Arb.element("CNY", "USD", "JPY").draw(ids.size * 2)

        val old = helper.createDatabase(name, 8)
        val expected = ids.mapIndexed { i, id ->
            old.execSQL(
                "INSERT INTO invest_exchange (id, occurredAt, fromCurrency, fromMinor, toCurrency, toMinor, channel, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(id, times[i], currencies[2 * i], fromMinors[i], currencies[2 * i + 1], toMinors[i], channels[i], notes[i]),
            )
            val toE8 = if (toMinors[i] <= 9_000_000_000_000L) toMinors[i] * 1_000_000 else toMinors[i]
            listOf(id, times[i], currencies[2 * i], fromMinors[i], currencies[2 * i + 1], toE8, "integer", channels[i], notes[i])
        }
        old.close()

        val migrated = migrate(9)
        val actual = migrated.query(
            "SELECT id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, typeof(toE8), channel, note FROM invest_exchange ORDER BY id",
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(listOf(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), c.getString(4), c.getLong(5), c.getString(6), c.getString(7), c.getString(8)))
                }
            }
        }
        assertEquals(120, actual.size)
        assertEquals(expected, actual)
        assertEquals(emptyList<String>(), rows(migrated, "PRAGMA foreign_key_check"))
        migrated.close()
    }

    // 2.A3 + 补充（自增计数正好一行、没有 _new）
    @Test
    fun `8 to 9 keeps the exchange id counter so a deleted id is never reused`() {
        helper.createDatabase(name, 8).apply {
            for (id in 1L..5L) exchangeV8(id, 100)
            execSQL("DELETE FROM invest_exchange WHERE id = 5")
            close()
        }
        val migrated = migrate(9)
        migrated.execSQL(
            "INSERT INTO invest_exchange (occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note) VALUES (0, 'CNY', 1, 'USD', 1, '', '')",
        )
        assertEquals(6L, long(migrated, "SELECT max(id) FROM invest_exchange"))
        assertEquals(6L, long(migrated, "SELECT seq FROM sqlite_sequence WHERE name = 'invest_exchange'"))
        assertOneSequenceRow(migrated, "invest_exchange")
        migrated.close()
    }

    // 2.A3 边界补充：旧表的行全删光了（新表拷过去是空的），编号也不能从 1 重来
    @Test
    fun `8 to 9 keeps the counter even when every exchange row was deleted`() {
        helper.createDatabase(name, 8).apply {
            for (id in 1L..3L) exchangeV8(id, 100)
            execSQL("DELETE FROM invest_exchange")
            close()
        }
        val migrated = migrate(9)
        migrated.execSQL(
            "INSERT INTO invest_exchange (occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note) VALUES (0, 'CNY', 1, 'USD', 1, '', '')",
        )
        assertEquals(4L, long(migrated, "SELECT max(id) FROM invest_exchange"))
        assertOneSequenceRow(migrated, "invest_exchange")
        migrated.close()
    }

    // 2.A4
    @Test
    fun `8 to 9 on a table that never had a row starts ids at 1`() {
        helper.createDatabase(name, 8).close()
        val migrated = migrate(9)
        assertEquals(0L, long(migrated, "SELECT count(*) FROM sqlite_sequence WHERE name LIKE 'invest_exchange%'"))
        migrated.execSQL(
            "INSERT INTO invest_exchange (occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note) VALUES (0, 'CNY', 1, 'USD', 1, '', '')",
        )
        assertEquals(1L, long(migrated, "SELECT max(id) FROM invest_exchange"))
        val fresh = helper.createDatabase(other, 9)
        assertEquals(objectNames(fresh), objectNames(migrated))
        fresh.close()
        migrated.close()
    }

    // ---------- 10 → 11：invest_trade、invest_price ----------

    // 2.B1
    @Test
    fun `10 to 11 trade and price tables, indices and foreign keys equal a fresh version 11 database`() {
        helper.createDatabase(name, 10).apply {
            securities(1)
            tradeV10(1, 1, 4_025_000)
            tradeV10(2, 1, 4_100_000)
            priceV10(1, 1, 4_086_000)
            priceV10(2, 1, 4_090_000)
            close()
        }
        val migrated = migrate(11)
        val fresh = helper.createDatabase(other, 11)
        assertEquals(schemaOf(fresh, "invest_trade", "invest_price"), schemaOf(migrated, "invest_trade", "invest_price"))
        assertEquals(4, schemaOf(migrated, "invest_trade", "invest_price").size) // 两张表 + 两个索引
        for (table in listOf("invest_trade", "invest_price")) {
            assertEquals("$table 外键", foreignKeys(fresh, table), foreignKeys(migrated, table))
            assertEquals("$table 外键：删证券连带删", listOf("invest_security|securityId|id|NO ACTION|CASCADE|NONE"), foreignKeys(migrated, table))
        }
        assertEquals(objectNames(fresh), objectNames(migrated))
        assertEquals(emptyList<String>(), rows(migrated, "PRAGMA foreign_key_check"))
        fresh.close()
        migrated.close()
    }

    // 2.B2
    @Test
    fun `10 to 11 every generated trade and price row maps by the x100 rule and nothing else changes`() {
        val n = 100
        val edges = listOf(0L, 1L, Long.MAX_VALUE / 100, Long.MAX_VALUE / 100 + 1, Long.MAX_VALUE)
        fun prices() = edges + Arb.long(0L..1_000_000_000_000L).draw(n - edges.size)
        fun oracle(p: Long) = if (p > Long.MAX_VALUE / 100) Long.MAX_VALUE else p * 100
        val tradePrices = prices()
        val pricePrices = prices()
        val securities = Arb.long(1L..3L).draw(2 * n)
        val types = Arb.element("BUY", "SELL", "DIVIDEND", "OPENING").draw(n)
        val longs = Arb.long().draw(5 * n)
        val notes = tricky.draw(n)

        val old = helper.createDatabase(name, 10)
        old.securities(3)
        val expectedTrades = (0 until n).map { i ->
            val id = (i + 1).toLong()
            val (time, qty, fee, gross) = listOf(longs[4 * i], longs[4 * i + 1], longs[4 * i + 2], longs[4 * i + 3])
            old.execSQL(
                "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(id, securities[i], types[i], time, qty, tradePrices[i], fee, gross, notes[i]),
            )
            listOf(id, securities[i], types[i], time, qty, oracle(tradePrices[i]), "integer", fee, gross, notes[i])
        }
        val expectedPrices = (0 until n).map { i ->
            val id = (i + 1).toLong()
            val entered = longs[4 * n + i]
            old.execSQL(
                "INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(id, securities[n + i], pricePrices[i], entered),
            )
            listOf(id, securities[n + i], oracle(pricePrices[i]), "integer", entered)
        }
        old.close()

        val migrated = migrate(11)
        val trades = migrated.query(
            "SELECT id, securityId, type, occurredAt, qtyE8, priceE8, typeof(priceE8), fee, gross, note FROM invest_trade ORDER BY id",
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(listOf(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), c.getLong(4), c.getLong(5), c.getString(6), c.getLong(7), c.getLong(8), c.getString(9)))
                }
            }
        }
        val prices = migrated.query("SELECT id, securityId, priceE8, typeof(priceE8), enteredAt FROM invest_price ORDER BY id").use { c ->
            buildList { while (c.moveToNext()) add(listOf(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4))) }
        }
        assertEquals(n, trades.size)
        assertEquals(n, prices.size)
        assertEquals(expectedTrades, trades)
        assertEquals(expectedPrices, prices)
        assertEquals(emptyList<String>(), rows(migrated, "PRAGMA foreign_key_check"))
        migrated.close()
    }

    // 2.B3 + 补充（每张表自增计数正好一行、没有 _new）
    @Test
    fun `10 to 11 keeps both id counters so deleted ids are never reused`() {
        helper.createDatabase(name, 10).apply {
            securities(1)
            for (id in 1L..4L) tradeV10(id, 1, 1_000_000)
            for (id in 1L..3L) priceV10(id, 1, 1_000_000)
            execSQL("DELETE FROM invest_trade WHERE id = 4")
            execSQL("DELETE FROM invest_price WHERE id = 3")
            close()
        }
        val migrated = migrate(11)
        migrated.execSQL(
            "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) VALUES (1, 'BUY', 0, 1, 1, 0, 0, '')",
        )
        migrated.execSQL("INSERT INTO invest_price (securityId, priceE8, enteredAt) VALUES (1, 1, 0)")
        assertEquals(5L, long(migrated, "SELECT max(id) FROM invest_trade"))
        assertEquals(4L, long(migrated, "SELECT max(id) FROM invest_price"))
        assertOneSequenceRow(migrated, "invest_trade")
        assertOneSequenceRow(migrated, "invest_price")
        migrated.close()
    }

    // 2.B4
    @Test
    fun `8 to 11 chain on a filled file gives the hand computed values`() {
        helper.createDatabase(name, 8).apply {
            securities(1)
            exchangeV8(1, 72_000)
            exchangeV8(2, 9_000_000_000_001)
            tradeV10(1, 1, 4_025_000)
            tradeV10(2, 1, Long.MAX_VALUE / 100 + 1)
            priceV10(1, 1, 4_086_000)
            close()
        }
        val migrated = migrate(11)
        // 72_000 分 × 1_000_000 = 72_000_000_000；9_000_000_000_001 超过 9e12，原样不动
        assertEquals(
            listOf("1|72000000000|integer|1|1", "2|9000000000001|integer|1|1"),
            rows(migrated, "SELECT id, toE8, typeof(toE8), fromExternal, toExternal FROM invest_exchange ORDER BY id"),
        )
        // 4_025_000 × 100 = 402_500_000；Long.MAX/100 + 1 乘不下，记成整数上限
        assertEquals(
            listOf("1|402500000|integer", "2|${Long.MAX_VALUE}|integer"),
            rows(migrated, "SELECT id, priceE8, typeof(priceE8) FROM invest_trade ORDER BY id"),
        )
        // 4_086_000 × 100 = 408_600_000
        assertEquals(listOf("1|408600000"), rows(migrated, "SELECT id, priceE8 FROM invest_price ORDER BY id"))
        assertEquals(0L, long(migrated, "SELECT count(*) FROM invest_cash"))
        assertEquals(emptyList<String>(), rows(migrated, "PRAGMA foreign_key_check"))
        migrated.close()
    }
}
