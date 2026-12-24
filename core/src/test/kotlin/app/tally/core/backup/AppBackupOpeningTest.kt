package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.golden
import app.tally.core.backup.AppBackupSamples.goldenInvest
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 期初持仓进备份：编解码、校验、样本文件。矩阵 WI-6-01..07。全部假数据。 */
class AppBackupOpeningTest {
    private val at = 1_767_196_800_000L // 2026-01-01 00:00 +08:00

    private val opening = BackupTrade(1, 1, TradeType.OPENING, at, 10_000_000_000, 1_000_000_000, 500, 100_000, "期初")
    private val sell = BackupTrade(2, 1, TradeType.SELL, at + 86_400_000, 4_000_000_000, 1_200_000_000, 0, 48_000, "")

    private fun withTrades(vararg t: BackupTrade, settings: Map<String, String> = goldenInvest.settings): AppBackup =
        golden.copy(
            ledgers = golden.ledgers.map { l ->
                if (l.invest == null) l else l.copy(invest = l.invest!!.copy(trades = t.toList(), settings = settings))
            },
        )

    private fun ok(b: AppBackup) = assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(b))

    private fun bad(issue: AppBackupIssue, b: AppBackup) =
        assertEquals(AppBackupValidation.Invalid(issue), AppBackupValidator.validate(b))

    // WI-6-01
    @Test
    fun `an opening and a later sell survive encode then decode with gross and settings`() {
        val b = withTrades(opening, sell, settings = mapOf("invest.baseCurrency" to "CNY", "invest.rate.USD" to "138889"))
        val text = AppBackupCodec.encode(b)
        assertTrue(text.contains("\"type\": \"OPENING\""))
        assertEquals(AppBackupDecodeResult.Full(b), AppBackupCodec.decode(text))
        ok(b)
    }

    // WI-6-01: the checked-in sample file reads as exactly this backup
    @Test
    fun `the opening sample file reads as these trades and passes validation`() {
        val text = requireNotNull(javaClass.getResource("/backup/app-v6-opening-sample.json")) { "opening sample missing" }
            .readText(Charsets.UTF_8)
        val decoded = (AppBackupCodec.decode(text) as AppBackupDecodeResult.Full).backup
        assertEquals(10, decoded.formatVersion) // 第 6 版的文件，读出来已升到第 10 版
        val invest = decoded.ledgers.single { it.invest != null }.invest!!
        val second = BackupTrade(3, 2, TradeType.OPENING, at, 3_000_000_000_000, 3_333_300, 0, 100_000, "除不尽的成本")
        assertEquals(listOf(opening, sell.copy(occurredAt = 1_789_452_300_000), second), invest.trades)
        assertEquals(mapOf("invest.baseCurrency" to "CNY", "invest.rate.USD" to "138889"), invest.settings)
        ok(decoded)
    }

    // WI-6-02 (S5)
    @Test
    fun `any list of trades of any type round trips exactly`(): Unit = runBlocking {
        val trades: Arb<List<BackupTrade>> = arbitrary { rs ->
            val rnd = rs.random
            val notes = listOf("", "期初", "a\"b", "😀", "x\\y", "line\nbreak")
            List(rnd.nextInt(0, 8)) {
                BackupTrade(
                    it + 1L, 1, TradeType.entries.random(rnd), rnd.nextLong(), rnd.nextLong(1, 100_000_000_000_000_001L),
                    rnd.nextLong(0, 10_000_000_000_000_001L), rnd.nextLong(0, 10_000_000_000_001L), rnd.nextLong(0, 10_000_000_000_001L),
                    notes.random(rnd),
                )
            }
        }
        checkAll(PropTestConfig(iterations = 200), trades) { list ->
            val b = withTrades(*list.toTypedArray())
            assertEquals(AppBackupDecodeResult.Full(b), AppBackupCodec.decode(AppBackupCodec.encode(b)))
        }
    }

    // WI-6-03
    @Test
    fun `an unknown trade type is still refused as a corrupt file`() {
        val text = AppBackupCodec.encode(withTrades(opening, sell))
        assertEquals(AppBackupDecodeResult.Full(withTrades(opening, sell)), AppBackupCodec.decode(text))
        assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(text.replace("\"type\": \"OPENING\"", "\"type\": \"GIFT\"")))
    }

    // WI-6-05
    @Test
    fun `a well formed opening whose cost is not quantity times price is accepted`() {
        val o = opening.copy(qtyE8 = 3_000_000_000_000, priceE8 = 3_333_300, fee = 0, gross = 100_000)
        ok(withTrades(o))
        ok(withTrades(opening, sell))
        ok(withTrades(opening.copy(fee = 0)))
        ok(withTrades(opening.copy(gross = TradeMath.GROSS_MAX, fee = 10_000_000_000_000L)))
    }

    // WI-6-06
    @Test
    fun `an opening with an impossible cost or quantity is refused naming the row`() {
        val range = AppBackupIssue.OutOfRange(3, InvestTable.TRADE, 1)
        bad(range, withTrades(opening.copy(gross = 0)))
        bad(range, withTrades(opening.copy(gross = -1)))
        bad(range, withTrades(opening.copy(gross = TradeMath.GROSS_MAX + 1)))
        bad(range, withTrades(opening.copy(qtyE8 = 0)))
        // regression: a buy with a wrong gross is still a mismatch
        val buy = goldenInvest.trades[0]
        bad(AppBackupIssue.GrossMismatch(3, 1), withTrades(buy.copy(gross = buy.gross + 1)))
    }

    // WI-6-07
    @Test
    fun `the replay uses the opening cost and catches overselling`() {
        // sell happens before the opening
        bad(AppBackupIssue.Oversell(3, 2), withTrades(opening.copy(occurredAt = at + 86_400_000 * 2), sell))
        // sell more than the opening holds
        bad(AppBackupIssue.Oversell(3, 2), withTrades(opening, sell.copy(qtyE8 = 10_000_000_001, gross = 120_000)))
        // selling exactly everything is fine
        ok(withTrades(opening, sell.copy(qtyE8 = 10_000_000_000, gross = 120_000)))
    }

    @Test
    fun `validate never throws on random opening rows`() {
        val rnd = Random(9)
        repeat(500) {
            val t = opening.copy(
                qtyE8 = rnd.nextLong(), priceE8 = rnd.nextLong(), fee = rnd.nextLong(), gross = rnd.nextLong(), occurredAt = rnd.nextLong(),
            )
            AppBackupValidator.validate(withTrades(t, sell))
        }
    }
}
