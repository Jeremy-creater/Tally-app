package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.invest.Converted
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.data.BackupRepository
import app.tally.data.RestoreResult
import app.tally.data.invest.INVEST_TABLES
import app.tally.data.invest.InvestSnapshot
import app.tally.data.invest.RateResult
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.savedId
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import app.tally.ui.ledger.BASE_CURRENCIES
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * WI-11：投资仓库接进正式的 hub 和容器（真文件，全部假数据）。
 * 投资账本的数据写进它自己的 `ledger_<id>.db`；收支账本的备份、清空碰不到投资表；
 * 新建投资账本时写的本位币就是投资仓库读到的本位币。读库一律用原始 SQL。
 */
@RunWith(AndroidJUnit4::class)
class InvestWiringTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private fun createdId(result: LedgerCreateResult): Long {
        assertTrue("expected Created, got $result", result is LedgerCreateResult.Created)
        return (result as LedgerCreateResult.Created).id
    }

    /**
     * 像界面一样拿到账本 [id] 的容器后在锁外调用（清空、恢复会通过 hub 重定周期账闹钟，
     * 在 withLedger 的锁里调用会自己等自己）。
     */
    private suspend fun <T> on(c: AppContainer, id: Long, block: suspend (LedgerContainer) -> T): T =
        block(requireNotNull(c.hub.withLedger(id) { it }) { "ledger $id not open" })

    /** 5 张投资表在 [name] 库里各有几行（表不在时 count 会抛错）。 */
    private fun investCounts(name: String): List<Int> = INVEST_TABLES.map { files.count(name, it) }

    /** [name] 库的 sqlite_master 里有哪些投资表（排序）。 */
    private fun investTablesPresent(name: String): List<String> = files.raw(name) { db ->
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'invest_%' ORDER BY name", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    /** JSON 里出现过的全部键（递归）。 */
    private fun keys(value: Any?): List<String> = when (value) {
        is JSONObject -> value.keys().asSequence().toList().flatMap { k -> listOf(k) + keys(value.get(k)) }
        is JSONArray -> (0 until value.length()).flatMap { keys(value.get(it)) }
        else -> emptyList()
    }

    @Test
    fun `M7-11_01 an investment ledger writes its own file and reads back identically after a restart`() = runBlocking {
        val c = files.start()
        val id = createdId(c.hub.create(LedgerType.INVESTMENT, "投资", baseCurrency = "USD"))
        val before: InvestSnapshot = on(c, id) { l ->
            val p = okId(l.invest.createPortfolio("组合B", InvestCurrency.USD))
            val s = okId(l.invest.createSecurity(p, "苹果", "AAPL"))
            savedId(l.invest.saveTrade(draft(TradeType.BUY, s, "30", "400", "1", time = "2026-11-20 10:00")))
            l.invest.snapshot()
        }
        files.stop(c)

        val file = LedgerHub.fileName(id)
        assertEquals("ledger_$id.db", file)
        assertEquals(1, files.count(file, "invest_portfolio"))
        assertEquals(1, files.count(file, "invest_security"))
        assertEquals(1, files.count(file, "invest_trade"))
        val gross = files.raw(file) { db ->
            db.rawQuery("SELECT gross, fee FROM invest_trade", null).use { cur -> cur.moveToNext(); cur.getLong(0) to cur.getLong(1) }
        }
        assertEquals(1_200_000L to 100L, gross)
        assertEquals("USD", files.setting(file, LedgerHub.KEY_BASE_CURRENCY))
        assertEquals(listOf(0, 0, 0, 0, 0), investCounts(TALLY))

        val again = files.start()
        val (after, base) = on(again, id) { l -> l.invest.snapshot() to l.invest.baseCurrency() }
        assertEquals(before, after)
        assertEquals(InvestCurrency.USD, base)
        assertEquals(InvestCurrency.USD, after.base)
        assertEquals(1, after.portfolios.single().securities.single().trades.size)
        files.stop(again)
        assertEquals(listOf(0, 0, 0, 0, 0), investCounts(TALLY))
    }

    @Test
    fun `M7-11_02 a v5 backup of the cashbook at v7 restores identically and carries nothing of invest`() = runBlocking {
        val c = files.start()
        on(c, 1) { l -> UiFixture.seedFDec(l.db) }
        files.stop(c)
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(11, files.userVersion(TALLY))
        val dumpBefore = files.dump(TALLY)
        assertTrue("F-DEC seeded entries", files.count(TALLY, "entry") > 0)

        val again = files.start()
        val json = on(again, 1) { l ->
            val backup = BackupRepository(l.db, app.contentResolver, l.clock, l.onRulesChanged)
            val text = BackupCodec.encode(backup.snapshot())
            l.wipe.clearEntries()
            val decoded = BackupCodec.decode(text)
            assertTrue("decoded: $decoded", decoded is BackupDecodeResult.Ok)
            assertEquals(RestoreResult.Ok, backup.restore((decoded as BackupDecodeResult.Ok).snapshot))
            text
        }
        files.stop(again)

        assertEquals(dumpBefore, files.dump(TALLY))
        val investKeys = keys(JSONObject(json)).filter { it.contains("invest", ignoreCase = true) }
        assertEquals(emptyList<String>(), investKeys)
        // 规格变化（M8-5）：第 8 版多了兑换表。
        assertEquals((INVEST_TABLES + "invest_exchange" + "invest_cash").sorted(), investTablesPresent(TALLY))
        assertEquals(listOf(0, 0, 0, 0, 0), investCounts(TALLY))
    }

    @Test
    fun `M7-11_03 wiping the cashbook leaves its empty invest tables intact`() = runBlocking {
        val c = files.start()
        on(c, 1) { l -> UiFixture.seedFDec(l.db) }
        assertTrue(files.count(TALLY, "entry") > 0)
        on(c, 1) { l ->
            l.wipe.clearEntries()
            l.wipe.clearEntries()
        }
        files.stop(c)

        assertEquals(0, files.count(TALLY, "entry"))
        // 规格变化（M8-5）：第 8 版多了兑换表。
        assertEquals((INVEST_TABLES + "invest_exchange" + "invest_cash").sorted(), investTablesPresent(TALLY))
        assertEquals(listOf(0, 0, 0, 0, 0), investCounts(TALLY))
    }

    @Test
    fun `M7-11_04 the base currency hub_create writes is the one the invest repository reads`() = runBlocking {
        val c = files.start()
        val cny = createdId(c.hub.create(LedgerType.INVESTMENT, "默认"))
        val usdt = createdId(c.hub.create(LedgerType.INVESTMENT, "币", baseCurrency = "USDT"))
        val hkd = createdId(c.hub.create(LedgerType.INVESTMENT, "港股", baseCurrency = "HKD"))

        assertEquals(InvestCurrency.CNY, on(c, cny) { it.invest.baseCurrency() })
        assertEquals(InvestCurrency.USDT, on(c, usdt) { it.invest.baseCurrency() })
        assertEquals(InvestCurrency.HKD, on(c, hkd) { it.invest.baseCurrency() })

        on(c, hkd) { l ->
            assertEquals(RateResult.BaseCurrency, l.invest.setRate(InvestCurrency.HKD, 2_000_000))
            val rates = l.invest.snapshot().rates
            assertEquals(InvestCurrency.HKD, rates.base)
            assertEquals(Converted.Ok(1_234_567L), rates.convert(1_234_567L, InvestCurrency.HKD))
            assertEquals(1_000_000L, rates.rateE6(InvestCurrency.HKD))
        }

        // 新建页给的每个本位币代码，都能被投资仓库原样认出来（不会静悄悄落回人民币）。
        for ((code, _) in BASE_CURRENCIES) {
            val id = createdId(c.hub.create(LedgerType.INVESTMENT, "本位$code", baseCurrency = code))
            val read = on(c, id) { it.invest.baseCurrency() }
            assertNotNull(InvestCurrency.fromCode(code))
            assertEquals(code, read.code)
        }
    }
}
