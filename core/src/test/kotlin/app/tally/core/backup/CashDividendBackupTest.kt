package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.golden
import app.tally.core.backup.AppBackupSamples.goldenInvest
import app.tally.core.backup.AppBackupSamples.investLedger
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** F12-13：现金分红进备份（第 10 版）。全部假数据。 */
class CashDividendBackupTest {
    private val at = 1_767_196_800_000L

    private fun dividend(id: Long, gross: Long = 12_345, securityId: Long = 1, time: Long = at) =
        BackupTrade(id, securityId, TradeType.CASH_DIVIDEND, time, 0, 0, 0, gross, "到账")

    private val buy = BackupTrade(1, 1, TradeType.BUY, at, 1_000_000_000, 1_000_000_000, 0, 10_000, "")

    private fun withTrades(vararg t: BackupTrade): AppBackup = golden.copy(
        ledgers = golden.ledgers.map { l -> if (l.invest == null) l else l.copy(invest = l.invest!!.copy(trades = t.toList())) },
    )

    private fun decode(b: AppBackup) = AppBackupCodec.decode(AppBackupCodec.encode(b))

    private fun validate(b: AppBackup) = AppBackupValidator.validate(b)

    private fun outOfRange(id: Long) = AppBackupValidation.Invalid(AppBackupIssue.OutOfRange(3, InvestTable.TRADE, id))

    @Test
    fun `K1 two ledgers with all five types are version 10 and round trip`() {
        val trades = listOf(
            buy,
            BackupTrade(2, 1, TradeType.DIVIDEND, at + 1, 100_000_000, 0, 0, 0, ""),
            dividend(3, time = at + 2),
            BackupTrade(4, 1, TradeType.SELL, at + 3, 500_000_000, 1_000_000_000, 0, 5_000, ""),
            BackupTrade(5, 1, TradeType.OPENING, at + 4, 100_000_000, 100_000_000, 0, 100, ""),
            dividend(6, securityId = 2),
        )
        val b = golden.copy(
            formatVersion = AppBackup.FORMAT_VERSION,
            ledgers = golden.ledgers + investLedger(4, "港股", goldenInvest.copy(trades = trades)),
        ).let { g ->
            g.copy(ledgers = g.ledgers.map { l -> if (l.id != 3L) l else l.copy(invest = goldenInvest.copy(trades = trades)) })
        }
        assertEquals(10, b.formatVersion)
        assertEquals(AppBackupDecodeResult.Full(b), decode(b))
        assertEquals(AppBackupValidation.Ok, validate(b))
    }

    @Test
    fun `K2 the stored version 9 sample still reads with its trades and passes validation`() {
        val text = javaClass.getResource("/backup/app-v9-sample.json")!!.readText(Charsets.UTF_8)
        val b = (AppBackupCodec.decode(text) as AppBackupDecodeResult.Full).backup
        assertEquals(9, b.formatVersion)
        assertEquals(
            goldenInvest.trades.map { listOf(it.id, it.type, it.qtyE8, it.gross) },
            b.ledgers.single { it.invest != null }.invest!!.trades.map { listOf(it.id, it.type, it.qtyE8, it.gross) },
        )
        assertEquals(AppBackupValidation.Ok, validate(b))
    }

    @Test
    fun `K3 version 11 is newer`() {
        assertEquals(
            AppBackupDecodeResult.NewerVersion(11),
            AppBackupCodec.decode("""{"magic":"tally-backup","formatVersion":11}"""),
        )
    }

    @Test
    fun `K4 a cash dividend carries only an amount in range`() {
        val good = dividend(7)
        for (bad in listOf(
            good.copy(qtyE8 = 1), good.copy(priceE8 = 1), good.copy(fee = 1),
            good.copy(gross = 0), good.copy(gross = -1), good.copy(gross = TradeMath.GROSS_MAX + 1),
        )) assertEquals("$bad", outOfRange(7), validate(withTrades(bad)))
        for (g in listOf(1L, TradeMath.GROSS_MAX)) assertEquals(AppBackupValidation.Ok, validate(withTrades(dividend(7, g))))
    }

    @Test
    fun `K5 the other types still need a quantity`() {
        for (type in listOf(TradeType.BUY, TradeType.SELL, TradeType.DIVIDEND, TradeType.OPENING)) {
            val priced = type == TradeType.BUY || type == TradeType.SELL
            val row = BackupTrade(8, 1, type, at, 0, if (priced) 1_000_000_000 else 0, 0, if (type == TradeType.OPENING) 100 else 0, "")
            assertEquals("$type", outOfRange(8), validate(withTrades(row)))
        }
    }

    @Test
    fun `K6 a cash dividend adds no shares to the oversell check`() {
        val oversell = BackupTrade(3, 1, TradeType.SELL, at + 2, 1_100_000_000, 1_000_000_000, 0, 11_000, "")
        assertEquals(
            AppBackupValidation.Invalid(AppBackupIssue.Oversell(3, 3)),
            validate(withTrades(buy, dividend(2, time = at + 1), oversell)),
        )
    }

    @Test
    fun `K7 any cash dividends round trip and validate, any stray figure is refused`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 200), Arb.long()) { seed ->
            val rnd = Random(seed)
            val rows = List(rnd.nextInt(1, 6)) { dividend(it + 10L, rnd.nextLong(1, TradeMath.GROSS_MAX + 1), time = rnd.nextLong(0, at)) }
            val b = withTrades(*rows.toTypedArray()).copy(formatVersion = AppBackup.FORMAT_VERSION)
            assertEquals(AppBackupDecodeResult.Full(b), decode(b))
            assertEquals(AppBackupValidation.Ok, validate(b))
            val victim = rows.random(rnd)
            val v = rnd.nextLong(1, 1_000)
            val changed = when (rnd.nextInt(3)) {
                0 -> victim.copy(qtyE8 = v)
                1 -> victim.copy(priceE8 = v)
                else -> victim.copy(fee = v)
            }
            assertEquals(outOfRange(victim.id), validate(withTrades(*rows.map { if (it.id == victim.id) changed else it }.toTypedArray())))
        }
    }
}
