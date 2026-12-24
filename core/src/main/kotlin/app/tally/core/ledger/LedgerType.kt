package app.tally.core.ledger

/**
 * 账本类型。存进登记表时用 [encode] 的文字；这段文字是数据格式的一部分，不能改。
 */
enum class LedgerType(private val stored: String) {
    /** 收支账本（生活账本这种）。 */
    CASHBOOK("CASHBOOK"),

    /** 投资账本（M6 只有空壳）。 */
    INVESTMENT("INVESTMENT");

    fun encode(): String = stored

    companion object {
        /** 认不出的文字返回 null，不默认成收支账本——认错类型会把账本当成另一种打开。 */
        fun decode(text: String): LedgerType? = entries.firstOrNull { it.stored == text }
    }
}
