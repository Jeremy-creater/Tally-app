package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestInputError
import app.tally.core.invest.scan.ScanDefaults
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import java.time.LocalTime
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

private const val NOW_MS = 1_797_000_000_000L
private val T0945: LocalTime = LocalTime.of(9, 45)
private val T1400: LocalTime = LocalTime.of(14, 0)
private val EMPTY = ScanDefaults()

/** F20-23：组合默认值的读写和生命周期（R1～R9、S1～S5、P1、P2）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestScanDefaultsRepositoryTest {
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { NOW_MS }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private suspend fun portfolio(name: String): Long = okId(repo.createPortfolio(name, CNY))

    private fun pfRows(database: TallyDatabase = db): List<String> =
        database.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.pf%' ORDER BY `key`")

    private fun put(key: String, value: String) {
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO setting (`key`, value) VALUES (?, ?)", arrayOf(key, value))
    }

    private fun names(): List<String> = db.rawRows("SELECT name FROM invest_portfolio ORDER BY sortOrder, id")

    private suspend fun libraryDefaults(id: Long): ScanDefaults = repo.scanLibrary().defaults[id] ?: EMPTY

    private suspend fun set(id: Long, fee: Long?, time: LocalTime?) =
        assertEquals(PortfolioResult.Ok(id), repo.setScanDefaults(id, ScanDefaults(fee, time)))

    @Test
    fun `R1 a portfolio without keys has no defaults`() = runBlocking {
        val p = portfolio("个股组合")
        val s = okId(repo.createSecurity(p, "示例股票", "600001"))
        rawBuy(db, s)
        repo.setRate(USD, 7_000_000)
        assertEquals(EMPTY, repo.scanDefaults(p))
        assertEquals(EMPTY, libraryDefaults(p))
    }

    @Test
    fun `R2 each portfolio reads its own values, stored under its id`() = runBlocking {
        val a = portfolio("甲")
        val b = portfolio("乙")
        set(a, 37, T0945)
        set(b, 5, T1400)
        assertEquals(ScanDefaults(37, T0945), repo.scanDefaults(a))
        assertEquals(ScanDefaults(5, T1400), repo.scanDefaults(b))
        assertEquals(
            listOf("invest.pfFee.$a|37", "invest.pfFee.$b|5", "invest.pfTime.$a|09:45", "invest.pfTime.$b|14:00").sorted(),
            pfRows(),
        )
        assertEquals(ScanDefaults(37, T0945), libraryDefaults(a))
        assertEquals(ScanDefaults(5, T1400), libraryDefaults(b))
    }

    @Test
    fun `R3 zero is stored, clearing removes only that key`() = runBlocking {
        val p = portfolio("甲")
        set(p, 0, T0945)
        assertEquals(listOf("invest.pfFee.$p|0", "invest.pfTime.$p|09:45"), pfRows())
        assertEquals(ScanDefaults(0, T0945), repo.scanDefaults(p))
        set(p, null, T0945)
        assertEquals(listOf("invest.pfTime.$p|09:45"), pfRows())
        set(p, null, T0945)
        assertEquals(listOf("invest.pfTime.$p|09:45"), pfRows())
        set(p, 37, null)
        assertEquals(listOf("invest.pfFee.$p|37"), pfRows())
        set(p, 37, null)
        assertEquals(ScanDefaults(37, null), repo.scanDefaults(p))
    }

    @Test
    fun `R4 out of range writes are refused and seconds are dropped`() = runBlocking {
        val p = portfolio("甲")
        set(p, 37, null)
        assertEquals(PortfolioResult.BadFee(InvestInputError.Negative), repo.setScanDefaults(p, ScanDefaults(-1, T1400)))
        assertEquals(
            PortfolioResult.BadFee(InvestInputError.OverCap),
            repo.setScanDefaults(p, ScanDefaults(FeeParser.MAX_MINOR + 1, T1400)),
        )
        assertEquals(listOf("invest.pfFee.$p|37"), pfRows())
        set(p, 37, LocalTime.of(9, 45, 30))
        assertEquals(listOf("invest.pfFee.$p|37", "invest.pfTime.$p|09:45"), pfRows())
    }

    @Test
    fun `R5 junk stored values read as empty, one bad item does not hide the other`() = runBlocking {
        val p = portfolio("甲")
        put("invest.pfFee.$p", "0.20")
        put("invest.pfTime.$p", "abc")
        put("invest.pfFee.zz", "5")
        assertEquals(EMPTY, repo.scanDefaults(p))
        assertEquals(EMPTY, libraryDefaults(p))
        put("invest.pfTime.$p", "09:45")
        assertEquals(ScanDefaults(null, T0945), repo.scanDefaults(p))
        assertEquals(ScanDefaults(null, T0945), libraryDefaults(p))
        put("invest.pfFee.$p", "37")
        put("invest.pfTime.$p", "9:45")
        assertEquals(ScanDefaults(37, null), repo.scanDefaults(p))
        assertEquals(ScanDefaults(37, null), libraryDefaults(p))
    }

    @Test
    fun `R6 deleting a portfolio deletes its keys and nothing else`() = runBlocking {
        val a = portfolio("甲")
        val b = portfolio("乙")
        set(a, 37, T0945)
        set(b, 5, T1400)
        assertEquals(PortfolioResult.Ok(a), repo.deletePortfolio(a))
        assertEquals(listOf("invest.pfFee.$b|5", "invest.pfTime.$b|14:00"), pfRows())
        okId(repo.createSecurity(b, "示例股票", "600001"))
        assertEquals(PortfolioResult.NotEmpty(1), repo.deletePortfolio(b))
        assertEquals(listOf("invest.pfFee.$b|5", "invest.pfTime.$b|14:00"), pfRows())
    }

    @Test
    fun `R7 rename, move and currency change keep the values on the same portfolio`() = runBlocking {
        val a = portfolio("甲")
        val b = portfolio("乙")
        set(a, 37, T0945)
        repo.renamePortfolio(a, "新名")
        repo.movePortfolio(a, 1)
        repo.updatePortfolio(a, "新名", USD, null, null)
        assertEquals(ScanDefaults(37, T0945), repo.scanDefaults(a))
        repo.setPortfolioCurrency(a, CNY)
        assertEquals(ScanDefaults(37, T0945), repo.scanDefaults(a))
        assertEquals(EMPTY, repo.scanDefaults(b))
    }

    @Test
    fun `R8 a failed key delete keeps the portfolio and both keys`() = runBlocking {
        val p = portfolio("甲")
        set(p, 37, T0945)
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_del BEFORE DELETE ON setting BEGIN SELECT RAISE(ABORT, 'no'); END")
        try {
            repo.deletePortfolio(p)
            fail("expected the delete to throw")
        } catch (e: android.database.sqlite.SQLiteException) {
            assertTrue("$e", e.message.orEmpty().contains("no"))
        }
        assertEquals(listOf("甲"), names())
        assertEquals(listOf("invest.pfFee.$p|37", "invest.pfTime.$p|09:45"), pfRows())
    }

    @Test
    fun `R9 random operation sequences agree with a model`() = runBlocking {
        for (seed in 1..5) {
            val database = inMemoryDb()
            try {
                val r = InvestRepository(database, { NOW_MS }, Dispatchers.Default)
                val random = Random(seed)
                val model = linkedMapOf<Long, ScanDefaults>()
                var made = 0
                suspend fun create() {
                    made++
                    model[okId(r.createPortfolio("组合$made", CNY))] = EMPTY
                }
                repeat(3) { create() }
                repeat(50) { step ->
                    if (model.isEmpty()) create()
                    val id = model.keys.random(random)
                    val old = model.getValue(id)
                    when (random.nextInt(5)) {
                        0 -> {
                            val next = old.copy(feeMinor = if (random.nextBoolean()) random.nextLong(0, 1000) else null)
                            r.setScanDefaults(id, next)
                            model[id] = next
                        }
                        1 -> {
                            val next = old.copy(time = if (random.nextBoolean()) LocalTime.of(random.nextInt(24), random.nextInt(60)) else null)
                            r.setScanDefaults(id, next)
                            model[id] = next
                        }
                        2 -> r.setScanDefaults(id, ScanDefaults(-1L - random.nextInt(10), T1400))
                        3 -> {
                            r.deletePortfolio(id)
                            model.remove(id)
                        }
                        else -> create()
                    }
                    val where = "seed $seed step $step"
                    val library = r.scanLibrary().defaults
                    for ((pid, expected) in model) {
                        assertEquals(where, expected, r.scanDefaults(pid))
                        assertEquals(where, expected, library[pid] ?: EMPTY)
                    }
                    val keys = model.flatMap { (pid, d) ->
                        listOfNotNull(d.feeMinor?.let { "invest.pfFee.$pid" }, d.time?.let { "invest.pfTime.$pid" })
                    }.sorted()
                    assertEquals(where, keys, pfRows(database).map { it.substringBefore('|') })
                }
            } finally {
                database.close()
            }
        }
    }

    @Test
    fun `S1 creating with defaults stores the portfolio and both keys`() = runBlocking {
        val p = okId(repo.createPortfolio("个股组合", CNY, scan = ScanDefaultsInput("0.37", T0945)))
        assertEquals(listOf("个股组合"), names())
        assertEquals(listOf("invest.pfFee.$p|37", "invest.pfTime.$p|09:45"), pfRows())
    }

    @Test
    fun `S2 a bad fee saves none of the form`() = runBlocking {
        assertRefusedUnchanged(db, PortfolioResult.BadFee(InvestInputError.Negative)) {
            repo.createPortfolio("个股组合", CNY, scan = ScanDefaultsInput("-1", T0945))
        }
        assertEquals(emptyList<String>(), names())
        val p = okId(repo.createPortfolio("甲", CNY, 10, scan = ScanDefaultsInput("0.37", T0945)))
        assertRefusedUnchanged(db, PortfolioResult.BadFee(InvestInputError.NotANumber)) {
            repo.updatePortfolio(p, "新名", CNY, 20, null, ScanDefaultsInput("abc", T1400))
        }
        assertEquals(listOf("甲"), names())
        assertEquals(listOf("invest.pfFee.$p|37", "invest.pfTime.$p|09:45"), pfRows())
    }

    @Test
    fun `S3 another bad field leaves the defaults alone`() = runBlocking {
        portfolio("甲")
        val p = portfolio("乙")
        set(p, 5, T1400)
        assertRefusedUnchanged(db, PortfolioResult.Duplicate) {
            repo.updatePortfolio(p, "甲", CNY, null, null, ScanDefaultsInput("0.37", T0945))
        }
        assertRefusedUnchanged(db, PortfolioResult.OutOfRange) {
            repo.updatePortfolio(p, "乙", CNY, 101, null, ScanDefaultsInput("0.37", T0945))
        }
        assertRefusedUnchanged(db, PortfolioResult.Duplicate) {
            repo.createPortfolio("甲", CNY, scan = ScanDefaultsInput("0.37", T0945))
        }
        assertEquals(listOf("invest.pfFee.$p|5", "invest.pfTime.$p|14:00"), pfRows())
        assertEquals(PortfolioResult.Ok(p), repo.updatePortfolio(p, "乙", CNY, null, null, ScanDefaultsInput("0.37", T0945)))
        assertEquals(listOf("invest.pfFee.$p|37", "invest.pfTime.$p|09:45"), pfRows())
    }

    @Test
    fun `S4 a failing setting write rolls the portfolio back`() = runBlocking {
        val p = portfolio("甲")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_ins BEFORE INSERT ON setting BEGIN SELECT RAISE(ABORT, 'no'); END")
        suspend fun throws(block: suspend () -> Unit) {
            try {
                block()
                fail("expected the write to throw")
            } catch (e: android.database.sqlite.SQLiteException) {
                assertTrue("$e", e.message.orEmpty().contains("no"))
            }
        }
        throws { repo.createPortfolio("个股组合", CNY, scan = ScanDefaultsInput("0.37", T0945)) }
        throws { repo.updatePortfolio(p, "新名", CNY, null, null, ScanDefaultsInput("0.37", T0945)) }
        assertEquals(listOf("甲"), names())
        assertEquals(emptyList<String>(), pfRows())
    }

    @Test
    fun `S5 a refused currency change keeps name, currency and both keys`() = runBlocking {
        val p = portfolio("甲")
        rawBuy(db, okId(repo.createSecurity(p, "示例股票", "600001")))
        set(p, 37, T0945)
        assertRefusedUnchanged(db, PortfolioResult.HasTrades) {
            repo.updatePortfolio(p, "新名", USD, null, null, ScanDefaultsInput("0.52", LocalTime.of(14, 35)))
        }
        assertEquals(listOf("甲|CNY"), db.rawRows("SELECT name, currency FROM invest_portfolio"))
        assertEquals(listOf("invest.pfFee.$p|37", "invest.pfTime.$p|09:45"), pfRows())
    }

    @Test
    fun `P1 wiping the ledger keeps the portfolios and their defaults`() = runBlocking {
        val a = portfolio("甲")
        val b = portfolio("乙")
        for (p in listOf(a, b)) rawBuy(db, okId(repo.createSecurity(p, "示例股票", "600001")))
        put("invest.alias.示例", "1")
        set(a, 37, T0945)
        set(b, 5, T1400)
        val before = pfRows()
        repo.wipe()
        assertEquals(0L, db.rawLong("SELECT COUNT(*) FROM invest_trade"))
        assertEquals(emptyList<String>(), db.rawRows("SELECT `key` FROM setting WHERE `key` LIKE 'invest.alias.%'"))
        assertEquals(listOf("甲", "乙"), names())
        assertEquals(4, before.size)
        assertEquals(before, pfRows())
    }

    @Test
    fun `P2 switching the base currency there and back keeps the defaults`() = runBlocking {
        val a = portfolio("甲")
        set(a, 37, T0945)
        repo.setRate(USD, 7_000_000)
        val before = pfRows()
        assertTrue(repo.switchBaseCurrency(USD) is BaseSwitchResult.Switched)
        assertEquals(before, pfRows())
        assertTrue(repo.switchBaseCurrency(CNY) is BaseSwitchResult.Switched)
        assertEquals(2, before.size)
        assertEquals(before, pfRows())
    }
}
