package app.tally.core.ledger

/** 底栏的一格。[ADD] 是中间的“＋”，读屏念“记一笔”。 */
enum class BarItem(val label: String) {
    BOOK("记账"),
    REPORT("报表"),
    BUDGET("预算"),
    OVERVIEW("总览"),
    FLOW("流水"),
    EXCHANGE("兑换"),
    ADD("记一笔"),
    SETTINGS("设置"),
}

/** 底栏随账本类型变：五格，中间是“＋”，最后是设置。 */
object BottomBarLayout {
    fun of(type: LedgerType): List<BarItem> = when (type) {
        LedgerType.CASHBOOK -> listOf(BarItem.BOOK, BarItem.REPORT, BarItem.ADD, BarItem.BUDGET, BarItem.SETTINGS)
        LedgerType.INVESTMENT -> listOf(BarItem.OVERVIEW, BarItem.FLOW, BarItem.ADD, BarItem.EXCHANGE, BarItem.SETTINGS)
    }
}
