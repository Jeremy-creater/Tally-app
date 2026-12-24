package app.tally.core.invest

/** 市场名（PRD F12-11）：去掉首尾空白后 1～12 字，本账本内不重复（不分大小写）。 */
object MarketName {
    const val MAX_LENGTH: Int = 12

    /** [others] 是本账本所有市场 id → 名字；[selfId] 是正在改名的那个。 */
    fun validate(raw: String, others: Map<Long, String>, selfId: Long? = null): InvestNameResult =
        InvestNames.check(raw, MAX_LENGTH, others, selfId)
}
