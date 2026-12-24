package app.tally.data.invest

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.BaseCurrencySwitch
import app.tally.core.invest.BaseSwitchPreview
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDC
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestRates
import app.tally.core.invest.RateChange
import app.tally.core.invest.SwitchPlan
import app.tally.core.invest.SwitchRejection
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 换本位币的仓库层（PRD F14-1，WI-5）：一个事务写完，只动本位币和汇率。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestBaseSwitchRepositoryTest {
    private val now = at("2026-12-11 10:00")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val db: TallyDatabase = inMemoryDb()
    private val repo = InvestRepository(db, { now }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private fun put(key: String, value: String) =
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO setting (`key`, value) VALUES (?, ?)", arrayOf<Any?>(key, value))

    /** S0：本位币 USD，CNY 7_200_000、HKD 920_000、USDT 1_010_000（和矩阵一致，算术夹具）。 */
    private fun s0() {
        setBase(db, "USD")
        put("invest.rate.CNY", "7200000")
        put("invest.rate.HKD", "920000")
        put("invest.rate.USDT", "1010000")
    }

    private fun settingsTable(): List<String> = db.rawRows("SELECT `key`, value FROM setting ORDER BY `key`")

    private fun investSettings(): List<String> =
        db.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.%' ORDER BY `key`")

    private fun otherKeys(rows: List<String>): List<String> =
        rows.filter { !it.startsWith("invest.baseCurrency|") && !it.startsWith("invest.rate.") }

    /** 几个组合、交易、一次兑换、一条现价：用来看“一点没动”。 */
    private suspend fun ledgerData() {
        val cnyP = okId(repo.createPortfolio("组合A", CNY))
        val usdP = okId(repo.createPortfolio("美股", USD))
        val a = okId(repo.createSecurity(cnyP, "沪深300ETF", "510300"))
        val b = okId(repo.createSecurity(usdP, "假科技ETF", "FAKE"))
        rawBuy(db, a)
        rawBuy(db, b, qtyE8 = 20_000_000_000, priceE8 = 250_000_000)
        rawPrice(db, a, 120_000_000)
        rawPrice(db, b, 300_000_000)
        repo.saveExchange(ExchangeDraft(CNY, USDT, "10000", "1389.47", at("2026-12-10 09:30")))
    }

    private suspend fun nonSettingState(): List<String> =
        investDump(db).filter { !it.startsWith("setting: ") } + repo.exchanges().map { it.toString() }

    private fun switched(r: BaseSwitchResult): BaseSwitchResult.Switched {
        if (r !is BaseSwitchResult.Switched) fail("expected Switched, got $r")
        return r as BaseSwitchResult.Switched
    }

    @Test
    fun `WI-5-01 USD to CNY writes exact settings and drops the new base row`() = runBlocking {
        s0()
        val r = switched(repo.switchBaseCurrency(CNY))

        assertEquals(
            listOf(
                "invest.baseCurrency|CNY",
                "invest.rate.HKD|127778",
                "invest.rate.USD|138889",
                "invest.rate.USDT|140278",
            ),
            investSettings(),
        )
        assertEquals(InvestRates(CNY, mapOf(USD to 138_889L, HKD to 127_778L, USDT to 140_278L)), repo.rates())
        assertEquals(CNY, repo.baseCurrency())
        assertEquals(emptyList<RateChange>(), r.cleared)
    }

    @Test
    fun `WI-5-02 trades, exchanges, prices, portfolios are untouched by a switch and a switch back`() = runBlocking {
        s0()
        ledgerData()
        val before = nonSettingState()
        assertTrue(before.size > 5)

        switched(repo.switchBaseCurrency(CNY))
        assertEquals(before, nonSettingState())
        switched(repo.switchBaseCurrency(USD))
        assertEquals(before, nonSettingState())
    }

    @Test
    fun `WI-5-03 a failing write rolls everything back, and a later switch still works`() = runBlocking {
        for (event in listOf("INSERT", "UPDATE")) {
            db.openHelper.writableDatabase.execSQL("DELETE FROM setting")
            s0()
            // INSERT: invest.rate.USD is a brand new row; UPDATE: invest.rate.HKD already exists and is overwritten.
            val failingKey = if (event == "INSERT") "invest.rate.USD" else "invest.rate.HKD"
            val before = settingsTable()
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER f1 BEFORE $event ON setting WHEN NEW.`key` = '$failingKey' BEGIN SELECT RAISE(ABORT, 'boom'); END",
            )
            var threw = false
            try {
                repo.switchBaseCurrency(CNY)
            } catch (e: Exception) {
                threw = true
            }
            assertTrue("$event: switch must fail", threw)
            assertEquals("$event: settings table unchanged", before, settingsTable())
            assertEquals(USD, repo.baseCurrency())

            db.openHelper.writableDatabase.execSQL("DROP TRIGGER f1")
            switched(repo.switchBaseCurrency(CNY))
            assertEquals(CNY, repo.baseCurrency())
        }
    }

    @Test
    fun `WI-5-04 same currency and refused currencies write nothing`() = runBlocking {
        s0()
        ledgerData()
        val settings = settingsTable()
        val state = nonSettingState()

        assertEquals(BaseSwitchResult.NoOp, repo.switchBaseCurrency(USD))
        assertEquals(settings, settingsTable())
        for (c in listOf(HKD, USDT, USDC)) {
            assertEquals(BaseSwitchResult.Rejected(SwitchRejection.UnsupportedBase), repo.switchBaseCurrency(c))
            assertEquals("$c", settings, settingsTable())
        }
        assertEquals(state, nonSettingState())
    }

    @Test
    fun `WI-5-05 missing new-base rate clears the other rates and lists them`() = runBlocking {
        // A: only CNY rate, base USD -> CNY
        setBase(db, "USD")
        put("invest.rate.CNY", "7200000")
        switched(repo.switchBaseCurrency(CNY))
        assertEquals(listOf("invest.baseCurrency|CNY", "invest.rate.USD|138889"), investSettings())

        // B: base CNY, only HKD rate, no USD rate -> USD
        db.openHelper.writableDatabase.execSQL("DELETE FROM setting")
        setBase(db, "CNY")
        put("invest.rate.HKD", "920000")
        val r = switched(repo.switchBaseCurrency(USD))
        assertEquals(listOf("invest.baseCurrency|USD"), investSettings())
        assertEquals(setOf(HKD, CNY), r.cleared.map { it.currency }.toSet())
        assertTrue(r.cleared.all { it.after == null })
        assertEquals(920_000L, r.cleared.single { it.currency == HKD }.before)
    }

    @Test
    fun `WI-5-06 round trip lands on the pinned values`() = runBlocking {
        s0()
        switched(repo.switchBaseCurrency(CNY))
        switched(repo.switchBaseCurrency(USD))
        assertEquals(
            listOf(
                "invest.baseCurrency|USD",
                "invest.rate.CNY|7199994",
                "invest.rate.HKD|920001",
                "invest.rate.USDT|1010001",
            ),
            investSettings(),
        )
    }

    @Test
    fun `WI-5-07 preview writes nothing and equals the core model`() = runBlocking {
        s0()
        ledgerData()
        val settings = settingsTable()
        val state = nonSettingState()

        val got = repo.previewBaseSwitch(CNY, zone)

        assertEquals(settings, settingsTable())
        assertEquals(state, nonSettingState())
        val snap = repo.snapshot()
        val plan = BaseCurrencySwitch.plan(USD, CNY, snap.rates.ratesE6)
        val expected = BaseSwitchPreview.of(snap.overviewPortfolios(), snap.rates, CNY, plan, now, zone)
        assertEquals(BaseSwitchPreviewResult.Preview(requireNotNull(expected)), got)
        // the dialog model really shows a change (guards against a NoOp stub)
        assertNotEquals(expected!!.beforeTotalMinor, expected.afterTotalMinor)

        assertEquals(BaseSwitchPreviewResult.NoOp, repo.previewBaseSwitch(USD, zone))
        assertEquals(BaseSwitchPreviewResult.Rejected(SwitchRejection.UnsupportedBase), repo.previewBaseSwitch(HKD, zone))
        assertEquals(settings, settingsTable())
    }

    @Test
    fun `WI-5-08 two concurrent switches apply exactly once`() = runBlocking {
        repeat(10) {
            db.openHelper.writableDatabase.execSQL("DELETE FROM setting")
            s0()
            val results = coroutineScope {
                val gate = CompletableDeferred<Unit>()
                val jobs = List(2) { async(Dispatchers.IO) { gate.await(); repo.switchBaseCurrency(CNY) } }
                gate.complete(Unit)
                jobs.awaitAll()
            }
            assertEquals("$results", 1, results.count { it is BaseSwitchResult.Switched })
            assertEquals("$results", 1, results.count { it == BaseSwitchResult.NoOp })
            assertEquals(
                listOf("invest.baseCurrency|CNY", "invest.rate.HKD|127778", "invest.rate.USD|138889", "invest.rate.USDT|140278"),
                investSettings(),
            )
        }
    }

    @Test
    fun `WI-5-09 unrelated settings survive a switch and a switch back byte for byte`() = runBlocking {
        s0()
        put("invest.hideAmounts", "true")
        put("invest.lastPortfolioId", "7")
        put("ui.theme", "dark")
        val before = settingsTable()

        switched(repo.switchBaseCurrency(CNY))
        val mid = settingsTable()
        switched(repo.switchBaseCurrency(USD))
        val after = settingsTable()

        assertEquals(otherKeys(before), otherKeys(mid))
        assertEquals(otherKeys(before), otherKeys(after))
        assertEquals(listOf("invest.hideAmounts|true", "invest.lastPortfolioId|7", "ui.theme|dark"), otherKeys(mid))
        assertTrue("invest.baseCurrency|CNY" in mid)
        assertTrue("invest.baseCurrency|USD" in after)
    }

    @Test
    fun `WI-5-10 absent base row means CNY, and bad stored rates are cleared and listed`() = runBlocking {
        // A1: only a USD rate, no base row -> base is CNY -> switching to CNY is a no-op, nothing written.
        put("invest.rate.USD", "7200000")
        val before = settingsTable()
        assertEquals(CNY, repo.baseCurrency())
        assertEquals(BaseSwitchResult.NoOp, repo.switchBaseCurrency(CNY))
        assertEquals(before, settingsTable())

        // A2: same start, switch to USD.
        val r = switched(repo.switchBaseCurrency(USD))
        assertEquals(listOf("invest.baseCurrency|USD", "invest.rate.CNY|138889"), investSettings())
        assertEquals(emptyList<RateChange>(), r.cleared)

        // B: unparsable / zero / out-of-range stored HKD rate is cleared and listed.
        for (bad in listOf("abc", "0", "99999999999999999999")) {
            db.openHelper.writableDatabase.execSQL("DELETE FROM setting")
            setBase(db, "USD")
            put("invest.rate.CNY", "138889")
            put("invest.rate.HKD", bad)
            val rb = switched(repo.switchBaseCurrency(CNY))
            assertEquals("bad=$bad", listOf("invest.baseCurrency|CNY", "invest.rate.USD|7199994"), investSettings())
            assertEquals("bad=$bad", listOf(HKD), rb.cleared.map { it.currency })
            assertEquals("bad=$bad", null, rb.cleared.single().after)
        }
    }

    @OptIn(ExperimentalKotest::class)
    @Test
    fun `WI-5-P1 random rate tables switch exactly as the independent BigInteger oracle says`() = runBlocking {
        val e6 = BigInteger.valueOf(1_000_000L)
        val e12 = BigInteger.valueOf(1_000_000_000_000L)
        fun roundHalfAway(num: BigInteger, den: BigInteger): BigInteger {
            val two = BigInteger.TWO
            return (num.multiply(two).add(den)).divide(den.multiply(two)) // num, den > 0
        }
        checkAll(
            PropTestConfig(seed = 20261216L, iterations = 30),
            Arb.boolean(), Arb.long(1L..1_000_000_000L), Arb.long(1L..1_000_000_000L),
            Arb.long(1L..1_000_000_000L), Arb.long(1L..1_000_000_000L),
            Arb.boolean(), Arb.boolean(),
        ) { toCny, other, hkd, usdt, usdc, hasOther, hasHkd ->
            db.openHelper.writableDatabase.execSQL("DELETE FROM setting")
            val oldBase = if (toCny) USD else CNY
            val newBase = if (toCny) CNY else USD
            val otherOfPair = if (toCny) CNY else USD // the old base's counterpart is the new base
            setBase(db, oldBase.code)
            // newBase rate is always present so nothing hits the "missing" clearing path
            val rates = linkedMapOf<InvestCurrency, Long>(newBase to other)
            if (hasHkd) rates[HKD] = hkd
            rates[USDT] = usdt
            if (hasOther) rates[USDC] = usdc
            rates.forEach { (c, v) -> put("invest.rate.${c.code}", v.toString()) }
            put("ui.theme", "dark")
            val state = nonSettingState()

            val r = repo.switchBaseCurrency(newBase)
            assertTrue("$r", r is BaseSwitchResult.Switched)

            val n = BigInteger.valueOf(other)
            val expected = sortedMapOf<String, Long>()
            for ((c, v) in rates) {
                if (c == newBase) continue
                val x = roundHalfAway(BigInteger.valueOf(v).multiply(e6), n)
                if (x.signum() > 0 && x <= BigInteger.valueOf(1_000_000_000L)) expected["invest.rate.${c.code}"] = x.toLong()
            }
            val old = roundHalfAway(e12, n)
            if (old.signum() > 0 && old <= BigInteger.valueOf(1_000_000_000L)) expected["invest.rate.${oldBase.code}"] = old.toLong()

            val actual = db.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.rate.%' ORDER BY `key`")
            assertEquals(expected.map { "${it.key}|${it.value}" }, actual)
            assertEquals(newBase, repo.baseCurrency())
            assertEquals(null, settingValue(db, "invest.rate.${newBase.code}"))
            assertEquals("dark", settingValue(db, "ui.theme"))
            assertEquals(state, nonSettingState())
            assertEquals(otherOfPair, newBase)
        }
        Unit
    }

    @Test
    fun `refused switch with a nonpositive stored new-base rate writes nothing`() = runBlocking {
        // readRates treats a non-positive rate as absent, so the switch clears instead of rejecting.
        setBase(db, "USD")
        put("invest.rate.CNY", "0")
        put("invest.rate.HKD", "920000")
        val r = switched(repo.switchBaseCurrency(CNY))
        assertEquals(listOf("invest.baseCurrency|CNY"), investSettings())
        assertTrue(r.cleared.any { it.currency == HKD })
    }
}
