package app.tally.core.ledger

/** 首次建登记表时放进去的那本账本。 */
data class LedgerSeed(val id: Long, val name: String, val type: LedgerType, val colorKey: String, val iconKey: String)

object LedgerDefaults {
    /** 生活账本：id 1，收支类型，原来的深绿。 */
    val seed = LedgerSeed(
        id = 1,
        name = "生活账本",
        type = LedgerType.CASHBOOK,
        colorKey = LedgerPalette.colors.first().key,
        iconKey = "book",
    )

    /** 投资账本的记账本位币默认人民币。 */
    const val baseCurrency = "CNY"

    /** 新建账本时预选的图标。 */
    fun icon(type: LedgerType): String = when (type) {
        LedgerType.CASHBOOK -> "book"
        LedgerType.INVESTMENT -> "chart"
    }
}
