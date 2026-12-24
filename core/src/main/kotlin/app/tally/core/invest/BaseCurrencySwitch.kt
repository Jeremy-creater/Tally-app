package app.tally.core.invest

import app.tally.core.money.RateParser
import java.math.BigInteger

/** 一个币种的汇率“前 → 后”；[after] 为 null 表示被清空，要用户重新填。 */
data class RateChange(val currency: InvestCurrency, val before: Long?, val after: Long?)

enum class SwitchRejection { UnsupportedBase, InvalidRate }

sealed interface SwitchPlan {
    /** 换成当前本位币：什么都不改。 */
    data object NoOp : SwitchPlan

    data class Rejected(val reason: SwitchRejection) : SwitchPlan

    /** [ratesE6] 是新本位币下的汇率表（不含新本位币自己）；[changes] 是每个币种的前后清单。 */
    data class Switched(val ratesE6: Map<InvestCurrency, Long>, val changes: List<RateChange>) : SwitchPlan {
        val cleared: List<RateChange> get() = changes.filter { it.after == null }
    }
}

/**
 * 换本位币时重算参考汇率（PRD F14-1）。new(X) = round(old(X) × 1e6 ÷ old(新本位币))，0.5 远离 0，全程 BigInteger；
 * 旧本位币得 round(1e12 ÷ old(新本位币))。缺汇率、舍入成 0 或超过汇率上限的币种清空并列入清单。
 */
object BaseCurrencySwitch {
    private val E6 = BigInteger.valueOf(1_000_000L)
    private val E12 = BigInteger.valueOf(1_000_000_000_000L)
    private val SUPPORTED = setOf(InvestCurrency.CNY, InvestCurrency.USD)

    fun plan(oldBase: InvestCurrency, newBase: InvestCurrency, oldRatesE6: Map<InvestCurrency, Long>): SwitchPlan {
        if (newBase == oldBase) return SwitchPlan.NoOp
        if (newBase !in SUPPORTED) return SwitchPlan.Rejected(SwitchRejection.UnsupportedBase)
        val n = oldRatesE6[newBase]
        if (n != null && n <= 0) return SwitchPlan.Rejected(SwitchRejection.InvalidRate)
        val changes = mutableListOf<RateChange>()
        val table = linkedMapOf<InvestCurrency, Long>()
        for (c in InvestCurrency.entries) {
            if (c == newBase) continue
            val before = if (c == oldBase) E6.toLong() else oldRatesE6[c]
            val rate = if (c == oldBase) E6.toLong() else oldRatesE6[c]
            if (n == null) {
                if (before != null) changes += RateChange(c, before, null)
                continue
            }
            val num = if (c == oldBase) E12 else rate?.takeIf { it > 0 }?.let { BigInteger.valueOf(it).multiply(E6) }
            val after = num?.let { InvestRounding.divHalfAway(it, BigInteger.valueOf(n)) }
                ?.takeIf { it in 1..RateParser.MAX_MICROS }
            if (after != null) table[c] = after
            if (after != null || before != null) changes += RateChange(c, before, after)
        }
        return SwitchPlan.Switched(table, changes)
    }
}
