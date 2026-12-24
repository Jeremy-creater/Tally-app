package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.HKD
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestCurrency.USDC
import app.tally.core.invest.InvestCurrency.USDT
import app.tally.core.invest.InvestTradeGen.at
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.long
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlin.random.Random

/** 兑换测试共用的假数据和独立算出的期望值（不调用被测代码）。 */
internal object ExchangeTestData {
    /** 换入金额放大 1e8，“分”换过去乘 1e6：测试里的老数字都按分写，用这个换。 */
    fun cents(minor: Long): Long = minor * 1_000_000L

    val r1 = Exchange(1, at("2026-01-05 10:00"), CNY, 1_000_000, USDT, cents(138_947), "银行", "")
    val r2 = Exchange(2, at("2026-02-05 10:00"), CNY, 2_000_000, USDT, cents(278_552), "", "")
    val r3 = Exchange(3, at("2026-03-05 10:00"), USDT, 50_000, CNY, cents(361_250), "", "")
    val r4 = Exchange(4, at("2026-04-05 10:00"), USD, 100_000, USDT, cents(99_860), "", "")
    val X4 = listOf(r1, r2, r3, r4)

    private val priority = listOf(CNY, HKD, USDC, USDT, USD)

    /** (计价币金额, 基准币金额)。 */
    fun quoteBase(from: InvestCurrency, fromMinor: Long, to: InvestCurrency, toMinor: Long): Pair<Long, Long> =
        if (priority.indexOf(from) < priority.indexOf(to)) fromMinor to toMinor else toMinor to fromMinor

    /** 同上，但换入金额是放大 1e8 的整数，换出的分先乘 1e6，两边同一个倍数。 */
    fun quoteBaseE8(from: InvestCurrency, fromMinor: Long, to: InvestCurrency, toE8: Long): Pair<Long, Long> =
        quoteBase(from, cents(fromMinor), to, toE8)

    fun oracleRate(quoteMinor: Long, baseMinor: Long): BigInteger =
        BigDecimal.valueOf(quoteMinor).divide(BigDecimal.valueOf(baseMinor), 6, RoundingMode.HALF_UP).unscaledValue()

    fun text(minor: Long): String = "${minor / 100}.${(minor % 100).toString().padStart(2, '0')}"

    /** 1..1e11，各个数量级都常出现。 */
    val amountArb: Arb<Long> = arbitrary {
        var top = 1L
        repeat(Arb.long(0L, 11L).bind().toInt()) { top *= 10 }
        Arb.long(1L, top).bind()
    }

    /** 汇率一定算得出来的随机记录；时间从小池子里取，经常撞。 */
    fun record(rnd: Random, id: Long): Exchange {
        val from = InvestCurrency.entries[rnd.nextInt(InvestCurrency.entries.size)]
        val others = InvestCurrency.entries - from
        val to = others[rnd.nextInt(others.size)]
        val time = at("2026-01-15 10:00") + rnd.nextInt(0, 6) * 20L * 86_400_000L
        val channel = listOf("", "银行", "交易所", "朋友")[rnd.nextInt(4)]
        return Exchange(id, time, from, rnd.nextLong(100, 1_000_000_000), to, cents(rnd.nextLong(100, 1_000_000_000)), channel, "")
    }
}
