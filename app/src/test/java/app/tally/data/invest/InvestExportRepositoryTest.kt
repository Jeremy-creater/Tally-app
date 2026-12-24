package app.tally.data.invest

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.TradeType.BUY
import app.tally.core.invest.TradeType.DIVIDEND
import app.tally.core.invest.TradeType.SELL
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.ui.NothingOpensProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** 投资导出：读库、拼好名字、写进用户选的文件（这里用临时文件的 Uri）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestExportRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val db: TallyDatabase = inMemoryDb()
    private val otherDb: TallyDatabase = inMemoryDb()
    private val resolver: ContentResolver get() = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val repo = InvestRepository(db, { at("2026-12-11 10:00") }, Dispatchers.Default)
    private val export get() = InvestExportRepository(db, resolver, INVEST_ZONE)

    private val tradeHeader = "日期,时间,类型,组合,标的,代码,市场,币种,数量,成交价,成交额,手续费,花费或拿回,备注\r\n"
    private val exchangeHeader = "日期,时间,换出币种,换出金额,换入币种,换入金额,汇率,汇率说明,渠道,备注\r\n"

    @After
    fun close() {
        db.close()
        otherDb.close()
    }

    /** 两个组合；故意不按时间顺序记。另一本账本里也有数据，导出里不该出现。 */
    private suspend fun seed() {
        val cn = okId(repo.createPortfolio("A股", CNY))
        val us = okId(repo.createPortfolio("美股", USD))
        val market = okId(repo.createMarket("上交所"))
        val etf = okId(repo.createSecurity(cn, "沪深300ETF", "510300", market))
        val fund = okId(repo.createSecurity(us, "指数基金"))
        savedId(repo.saveTrade(draft(BUY, etf, "1000", "4.025", "5", "2026-03-02 09:30").copy(note = "定投")))
        savedId(repo.saveTrade(draft(SELL, etf, "200", "4.086", "5", "2026-09-15 14:05").copy(note = "x,\"y\"")))
        savedId(repo.saveTrade(draft(DIVIDEND, etf, "12.5", "", time = "2026-06-01 10:00")))
        savedId(repo.saveTrade(draft(BUY, fund, "10", "100.5", time = "2026-04-01 22:00")))
        saveExchange(ExchangeDraft(USDT, CNY, "500", "3612.5", at("2026-02-05 10:00"), "", "假的备注"))
        saveExchange(ExchangeDraft(CNY, USDT, "10000", "1389.47", at("2026-01-05 10:00"), "银行", ""))

        val other = InvestRepository(otherDb, { at("2026-12-11 10:00") }, Dispatchers.Default)
        val p = okId(other.createPortfolio("别的账本", CNY))
        val s = okId(other.createSecurity(p, "别的标的"))
        savedId(other.saveTrade(draft(BUY, s, "1", "1", time = "2026-05-01 10:00")))
        other.saveExchange(ExchangeDraft(CNY, USDT, "7", "1", at("2026-05-01 10:00")))
    }

    private suspend fun saveExchange(draft: ExchangeDraft) {
        val r = repo.saveExchange(draft)
        if (r !is ExchangeSaveResult.Saved) fail("expected Saved, got $r")
    }

    private fun text(file: File): String = String(file.readBytes(), Charsets.UTF_8)

    // 6.7
    @Test
    fun `the trade file holds every trade of this ledger with its names joined`() = runBlocking {
        seed()
        val file = tmp.newFile("trades.csv")

        val count = export.exportTrades(Uri.fromFile(file))

        assertEquals(
            "﻿" + tradeHeader +
                "2026-03-02,09:30,买入,A股,沪深300ETF,510300,上交所,人民币,1000,4.025,4025.00,5.00,4030.00,定投\r\n" +
                "2026-04-01,22:00,买入,美股,指数基金,,,美元,10,100.5,1005.00,0.00,1005.00,\r\n" +
                "2026-06-01,10:00,分红,A股,沪深300ETF,510300,上交所,人民币,12.5,,,,,\r\n" +
                "2026-09-15,14:05,卖出,A股,沪深300ETF,510300,上交所,人民币,200,4.086,817.20,5.00,812.20,\"x,\"\"y\"\"\"\r\n",
            text(file),
        )
        assertEquals(4, count)
        assertEquals(4L, db.rawLong("SELECT COUNT(*) FROM invest_trade"))
    }

    // 6.7
    @Test
    fun `the exchange file holds every exchange of this ledger, oldest first`() = runBlocking {
        seed()
        val file = tmp.newFile("exchanges.csv")

        val count = export.exportExchanges(Uri.fromFile(file))

        assertEquals(
            "﻿" + exchangeHeader +
                "2026-01-05,10:00,人民币,10000.00,USDT,1389.47,7.196989,1 USDT = 7.196989 CNY,银行,\r\n" +
                "2026-02-05,10:00,USDT,500.00,人民币,3612.50,7.225000,1 USDT = 7.225000 CNY,,假的备注\r\n",
            text(file),
        )
        assertEquals(2, count)
        assertEquals(2L, db.rawLong("SELECT COUNT(*) FROM invest_exchange"))
    }

    @Test
    fun `the cash file holds every cash record of this ledger, oldest first, and nothing from another ledger`() = runBlocking {
        repo.saveCash(CashDraft(CashKind.OUT, CNY, "300", at("2026-02-05 10:00"), "", "取走"))
        repo.saveCash(CashDraft(CashKind.OPENING, CNY, "50000.5", at("2026-01-05 10:00"), "银行", ""))
        InvestRepository(otherDb, { at("2026-12-11 10:00") }, Dispatchers.Default)
            .saveCash(CashDraft(CashKind.IN, CNY, "9", at("2026-03-01 10:00"), "", ""))
        val file = tmp.newFile("cash.csv")

        val count = export.exportCash(Uri.fromFile(file))

        assertEquals(
            "\uFEFF日期,时间,类型,币种,金额,渠道,备注\r\n" +
                "2026-01-05,10:00,期初资金,人民币,50000.50,银行,\r\n" +
                "2026-02-05,10:00,转出,人民币,300.00,,取走\r\n",
            text(file),
        )
        assertEquals(2, count)
    }

    @Test
    fun `an empty ledger exports only the header, replacing a longer old file`() = runBlocking {
        for ((name, header) in listOf("t.csv" to tradeHeader, "e.csv" to exchangeHeader)) {
            val file = tmp.newFile(name)
            file.writeBytes(ByteArray(10_000) { 'X'.code.toByte() })
            val uri = Uri.fromFile(file)

            val count = if (name == "t.csv") export.exportTrades(uri) else export.exportExchanges(uri)

            assertEquals(name, 0, count)
            assertEquals(name, "﻿" + header, text(file))
        }
    }

    // 6.8
    @Test
    fun `an unwritable file throws IOException and leaves the ledger as it was`() = runBlocking {
        seed()
        Robolectric.setupContentProvider(NothingOpensProvider::class.java, "app.tally.test.nothing")
        val before = everything()
        val uris = listOf(
            Uri.fromFile(File(tmp.root, "no/such/folder/out.csv")),
            Uri.parse("content://app.tally.test.nothing/file"),
        )

        for (uri in uris) {
            assertIOException("trades $uri") { export.exportTrades(uri) }
            assertIOException("exchanges $uri") { export.exportExchanges(uri) }
        }

        assertEquals(before, everything())
    }

    private fun everything(): List<String> = investDump(db) + db.rawRows("SELECT * FROM invest_exchange ORDER BY id")

    private suspend fun assertIOException(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            return
        }
        fail("$label: expected IOException")
    }
}
