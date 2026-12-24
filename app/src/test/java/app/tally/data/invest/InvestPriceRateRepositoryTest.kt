package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CurrentPrice
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestRates
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 投资仓库：现价记录和参考汇率（M7-10.09～10.12）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestPriceRateRepositoryTest {
    private var now = at("2026-12-11 10:00")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private suspend fun security(): Long {
        val p = okId(repo.createPortfolio("组合A", CNY))
        return okId(repo.createSecurity(p, "沪深300ETF", "510300"))
    }

    private fun priceRows(): List<String> = db.rawRows("SELECT securityId, priceE8, enteredAt FROM invest_price ORDER BY id")

    @Test
    fun `M7-10_09 every price entry is kept with its clock timestamp`() = runBlocking {
        val s = security()
        now = at("2026-12-10 20:00")
        priceId(repo.enterPrice(s, 408_600_000))
        now = at("2026-12-11 09:00")
        priceId(repo.enterPrice(s, 412_000_000))

        assertEquals(
            listOf("$s|408600000|${at("2026-12-10 20:00")}", "$s|412000000|${at("2026-12-11 09:00")}"),
            priceRows(),
        )
        val snap = repo.snapshot().security(s)
        assertEquals(CurrentPrice.Entered(412_000_000, at("2026-12-11 09:00")), snap.metrics.price)
        assertEquals(listOf(408_600_000L, 412_000_000L), snap.prices.map { it.priceE8 })
    }

    @Test
    fun `M7-10_10 invalid price entries are refused and write nothing`() = runBlocking {
        val s = security()
        assertRefusedUnchanged(db, PriceResult.NotPositive) { repo.enterPrice(s, 0) }
        assertRefusedUnchanged(db, PriceResult.NotPositive) { repo.enterPrice(s, -1) }
        assertRefusedUnchanged(db, PriceResult.OverCap) { repo.enterPrice(s, 10_000_000_000_000_001) }
        assertRefusedUnchanged(db, PriceResult.NoSuchSecurity) { repo.enterPrice(9_999, 1) }
        assertEquals(emptyList<String>(), priceRows())

        // the edges themselves are accepted
        priceId(repo.enterPrice(s, 1))
        priceId(repo.enterPrice(s, 10_000_000_000_000_000))
        assertEquals(2, priceRows().size)
    }

    @Test
    fun `M7-10_11 set, read and clear a rate - the base currency cannot have one`() = runBlocking {
        setBase(db, "CNY")
        assertEquals(CNY, repo.baseCurrency())

        assertEquals(RateResult.Ok, repo.setRate(USD, 7_200_000))
        assertEquals("7200000", settingValue(db, "invest.rate.USD"))
        assertEquals(InvestRates(CNY, mapOf(USD to 7_200_000L)), repo.rates())
        assertEquals(RateResult.Ok, repo.setRate(USD, 7_100_000))
        assertEquals("7100000", settingValue(db, "invest.rate.USD"))
        repo.clearRate(USD)
        assertEquals(null, settingValue(db, "invest.rate.USD"))
        assertEquals(InvestRates(CNY, emptyMap()), repo.rates())

        assertRefusedUnchanged(db, RateResult.BaseCurrency) { repo.setRate(CNY, 1_000_000) }
        assertRefusedUnchanged(db, RateResult.NotPositive) { repo.setRate(HKD, 0) }
        assertRefusedUnchanged(db, RateResult.OverCap) { repo.setRate(HKD, 1_000_000_001) }
        assertEquals(RateResult.Ok, repo.setRate(HKD, 1_000_000_000))
        assertEquals("1000000000", settingValue(db, "invest.rate.HKD"))
    }

    @Test
    fun `M7-10_11b the base currency is read from the ledger's setting`() = runBlocking {
        // no setting (cashbook files) means CNY
        assertEquals(CNY, repo.baseCurrency())
        setBase(db, "USD")
        assertEquals(USD, repo.baseCurrency())
        assertRefusedUnchanged(db, RateResult.BaseCurrency) { repo.setRate(USD, 7_200_000) }
        assertEquals(RateResult.Ok, repo.setRate(CNY, 138_000))
        assertEquals(InvestRates(USD, mapOf(CNY to 138_000L)), repo.rates())
        assertEquals(USD, repo.snapshot().base)
    }

    @Test
    fun `M7-10_11c unreadable stored rates are treated as not set`() = runBlocking {
        setBase(db, "CNY")
        val w = db.openHelper.writableDatabase
        w.execSQL("INSERT INTO setting (`key`, value) VALUES ('invest.rate.USD', 'abc')")
        w.execSQL("INSERT INTO setting (`key`, value) VALUES ('invest.rate.USDT', '0')")
        w.execSQL("INSERT INTO setting (`key`, value) VALUES ('invest.rate.HKD', '920000')")
        w.execSQL("INSERT INTO setting (`key`, value) VALUES ('invest.rate.CNY', '5')")
        assertEquals(InvestRates(CNY, mapOf(HKD to 920_000L)), repo.rates())
    }

    @Test
    fun `M7-10_12 a rate change leaves the trade and price tables byte-identical`() = runBlocking {
        for (seed in 1..10) {
            val db: TallyDatabase = inMemoryDb()
            try {
                val rnd = Random(seed)
                var clock = at("2026-12-11 10:00")
                val repo = InvestRepository(db, { clock }, Dispatchers.Default)
                setBase(db, "CNY")
                for ((name, currency) in listOf("美股" to USD, "加密" to USDT)) {
                    val p = okId(repo.createPortfolio(name, currency))
                    repeat(2) { k ->
                        val s = okId(repo.createSecurity(p, "标的$k"))
                        val buyQty = rnd.nextLong(10, 1000)
                        savedId(repo.saveTrade(draft(BUY, s, "$buyQty", "${rnd.nextLong(1, 500)}.${rnd.nextInt(10)}", "${rnd.nextInt(5)}", "2026-0${1 + k}-1${seed % 10} 10:00")))
                        savedId(repo.saveTrade(draft(SELL, s, "${rnd.nextLong(1, buyQty + 1)}", "${rnd.nextLong(1, 500)}", time = "2026-0${3 + k}-0${1 + seed % 9} 10:00")))
                        priceId(repo.enterPrice(s, rnd.nextLong(1, 1_000_000_000)))
                    }
                }
                val trades = db.rawRows("SELECT * FROM invest_trade ORDER BY id")
                val prices = db.rawRows("SELECT * FROM invest_price ORDER BY id")
                val others = db.rawRows("SELECT `key`, value FROM setting WHERE `key` NOT LIKE 'invest.rate.%' ORDER BY `key`")
                val restOfDump = investDump(db).filterNot { it.startsWith("setting: invest.rate.") }

                val touched = mutableSetOf<String>()
                repeat(5) {
                    val c = listOf(USD, USDT, InvestCurrency.USDC, HKD).random(rnd)
                    clock += 60_000
                    if (rnd.nextInt(3) == 0) {
                        repo.clearRate(c)
                    } else {
                        assertEquals(RateResult.Ok, repo.setRate(c, rnd.nextLong(1, 1_000_000_001)))
                    }
                    touched += "invest.rate.${c.code}"
                }

                assertEquals("seed $seed", trades, db.rawRows("SELECT * FROM invest_trade ORDER BY id"))
                assertEquals("seed $seed", prices, db.rawRows("SELECT * FROM invest_price ORDER BY id"))
                assertEquals("seed $seed", others, db.rawRows("SELECT `key`, value FROM setting WHERE `key` NOT LIKE 'invest.rate.%' ORDER BY `key`"))
                assertEquals("seed $seed", restOfDump, investDump(db).filterNot { it.startsWith("setting: invest.rate.") })
                val rateKeys = db.rawRows("SELECT `key` FROM setting WHERE `key` LIKE 'invest.rate.%'").toSet()
                assertEquals("seed $seed: only touched rate keys exist", true, touched.containsAll(rateKeys))
            } finally {
                db.close()
            }
        }
    }
}
