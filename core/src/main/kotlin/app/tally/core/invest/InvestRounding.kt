package app.tally.core.invest

import java.math.BigInteger

/** 投资账本共用的整数除法：四舍五入（0.5 远离 0），全程 BigInteger，结果放不进 Long 时给 null。 */
internal object InvestRounding {
    private val E14: BigInteger = BigInteger.TEN.pow(14)

    /** round(num / den)，0.5 远离 0；den ≠ 0。放不进 Long 时 null。 */
    fun divHalfAway(num: BigInteger, den: BigInteger): Long? {
        val q = num.abs().shiftLeft(1).add(den.abs()).divide(den.abs().shiftLeft(1))
        if (q.bitLength() > 63) return null
        return if (num.signum() * den.signum() < 0) -q.toLong() else q.toLong()
    }

    /**
     * 摊薄成本 E8 = round(N × 1e14 / Q)，0.5 远离 0。Q = 0 时 null；
     * 结果超出整数范围（极小的剩余数量配上很大的 N）也是 null，界面显示“—”，不崩溃。
     */
    fun dilutedCostE8(netMinor: Long, qtyE8: Long): Long? =
        if (qtyE8 == 0L) null else divHalfAway(BigInteger.valueOf(netMinor).multiply(E14), BigInteger.valueOf(qtyE8))

    /** 市值（分）= round(Q × 价格 / 1e14)，0.5 进位。放不进 Long 时 null。 */
    fun marketValue(qtyE8: Long, priceE8: Long): Long? =
        divHalfAway(BigInteger.valueOf(qtyE8).multiply(BigInteger.valueOf(priceE8)), E14)

    /** 收益率（0.01% 为单位）= round(盈亏 × 10000 / N)；N ≤ 0 时 null（不显示），放不进 Long 时也是 null。 */
    fun returnBp(plMinor: Long, netMinor: Long): Long? =
        if (netMinor <= 0) null
        else divHalfAway(BigInteger.valueOf(plMinor).multiply(BigInteger.valueOf(10_000)), BigInteger.valueOf(netMinor))
}
