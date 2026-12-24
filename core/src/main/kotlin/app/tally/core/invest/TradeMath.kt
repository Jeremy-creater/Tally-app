package app.tally.core.invest

import app.tally.core.money.MoneyResult
import java.math.BigInteger

/** 成交金额为什么算不出来。 */
sealed interface TradeAmountError {
    /** 数量 × 价格四舍五入后不到 1 分。 */
    data object GrossTooSmall : TradeAmountError

    /** 数量 × 价格超过单笔上限 1e13 分（包括超出整数范围）。 */
    data object GrossOverCap : TradeAmountError

    /** 期初持仓的显示价（成本 ÷ 数量）超出整数范围。 */
    data object DisplayPriceOverflow : TradeAmountError

    /** 卖出时费用比成交额还大。 */
    data object FeeExceedsGross : TradeAmountError
}

/** 一笔交易的金额（组合币种的分）：买入只有 [cost]，卖出只有 [proceeds]，份额分红全是 0，现金分红只有 [gross]（到账金额）。 */
data class TradeAmounts(val gross: Long, val cost: Long, val proceeds: Long)

sealed interface TradeAmountsResult {
    data class Ok(val amounts: TradeAmounts) : TradeAmountsResult
    data class Err(val error: TradeAmountError) : TradeAmountsResult
}

/**
 * 成交金额：成交额 = 数量E8 × 价格E8 / 1e14，四舍五入（0.5 进位，远离 0），乘积用 BigInteger 算。
 * 成交额必须在 1 分到 1e13 分之间。买入成本 = 成交额 + 费用；卖出所得 = 成交额 − 费用，费用不能超过成交额。
 */
object TradeMath {
    const val GROSS_MAX: Long = 10_000_000_000_000L

    private val E14: BigInteger = BigInteger.TEN.pow(14)
    private val HALF_E14: BigInteger = E14.shiftRight(1)
    private val GROSS_MAX_BIG: BigInteger = BigInteger.valueOf(GROSS_MAX)

    fun gross(qtyE8: Long, priceE8: Long): MoneyResult<TradeAmountError> {
        // Parsers only produce positive quantity and price; anything else cannot make a positive amount.
        if (qtyE8 <= 0 || priceE8 <= 0) return MoneyResult.Err(TradeAmountError.GrossTooSmall)
        val product = BigInteger.valueOf(qtyE8).multiply(BigInteger.valueOf(priceE8))
        val g = product.add(HALF_E14).divide(E14) // half away from zero (product > 0)
        return when {
            g.signum() == 0 -> MoneyResult.Err(TradeAmountError.GrossTooSmall)
            g > GROSS_MAX_BIG -> MoneyResult.Err(TradeAmountError.GrossOverCap)
            else -> MoneyResult.Ok(g.toLong())
        }
    }

    /** 买入成本：成交额 + 费用。费用必须在 0..1e13（[FeeParser] 保证），否则是调用方的错，直接抛异常。 */
    fun buyCost(qtyE8: Long, priceE8: Long, feeMinor: Long): MoneyResult<TradeAmountError> =
        when (val r = amounts(TradeType.BUY, qtyE8, priceE8, feeMinor)) {
            is TradeAmountsResult.Ok -> MoneyResult.Ok(r.amounts.cost)
            is TradeAmountsResult.Err -> MoneyResult.Err(r.error)
        }

    /** 卖出所得：成交额 − 费用；费用等于成交额可以（得 0），大于成交额拒绝。 */
    fun sellProceeds(qtyE8: Long, priceE8: Long, feeMinor: Long): MoneyResult<TradeAmountError> =
        when (val r = amounts(TradeType.SELL, qtyE8, priceE8, feeMinor)) {
            is TradeAmountsResult.Ok -> MoneyResult.Ok(r.amounts.proceeds)
            is TradeAmountsResult.Err -> MoneyResult.Err(r.error)
        }

    /**
     * 期初持仓的显示价 = round(成本 × 1e14 / 数量E8)，0.5 进位；只用于显示和“用成交价”，重放不读它。
     * 数量或成本不是正数，或结果放不进 Long 时返回 null（绝不回绕）。
     */
    fun displayPriceE8(qtyE8: Long, gross: Long): Long? {
        if (qtyE8 <= 0 || gross <= 0) return null
        val q = BigInteger.valueOf(qtyE8)
        val num = BigInteger.valueOf(gross).multiply(E14).shiftLeft(1).add(q)
        val p = num.divide(q.shiftLeft(1))
        return if (p.bitLength() <= 63) p.toLong() else null
    }

    /** 一笔交易的全部金额。期初持仓：成交额 = 传入的 [gross]，成本 = gross + 费用。份额分红只加数量：价格和费用不算，金额全是 0。现金分红：到账金额 = 传入的 [gross]，数量、价格、费用不算。 */
    fun amounts(type: TradeType, qtyE8: Long, priceE8: Long, feeMinor: Long, gross: Long = 0): TradeAmountsResult {
        if (type == TradeType.DIVIDEND) return TradeAmountsResult.Ok(TradeAmounts(0, 0, 0))
        if (type == TradeType.CASH_DIVIDEND) {
            return when {
                gross <= 0 -> TradeAmountsResult.Err(TradeAmountError.GrossTooSmall)
                gross > GROSS_MAX -> TradeAmountsResult.Err(TradeAmountError.GrossOverCap)
                else -> TradeAmountsResult.Ok(TradeAmounts(gross, 0, 0))
            }
        }
        require(feeMinor in 0..FeeParser.MAX_MINOR) { "fee out of range: $feeMinor" }
        if (type == TradeType.OPENING) {
            // 期初持仓：成本总额是输入，不用 数量 × 价格（价格被忽略）。
            return when {
                gross <= 0 -> TradeAmountsResult.Err(TradeAmountError.GrossTooSmall)
                gross > GROSS_MAX -> TradeAmountsResult.Err(TradeAmountError.GrossOverCap)
                else -> TradeAmountsResult.Ok(TradeAmounts(gross, gross + feeMinor, 0))
            }
        }
        val g = when (val r = gross(qtyE8, priceE8)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> return TradeAmountsResult.Err(r.error)
        }
        return when {
            type == TradeType.BUY -> TradeAmountsResult.Ok(TradeAmounts(g, g + feeMinor, 0))
            feeMinor > g -> TradeAmountsResult.Err(TradeAmountError.FeeExceedsGross)
            else -> TradeAmountsResult.Ok(TradeAmounts(g, 0, g - feeMinor))
        }
    }
}
