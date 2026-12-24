package app.tally.core.ledger

/** 选目标账本时需要知道的：id、类型、排序号。 */
data class LedgerRef(val id: Long, val type: LedgerType, val sortOrder: Int)

/** 自动记账和小部件记到哪本。 */
object TargetLedger {
    /**
     * 存下的那本还在且是收支账本就用它；否则用排序最前的收支账本（同号按 id）；
     * 一本收支账本都没有时返回 null（自动记账暂停）。
     */
    fun resolve(storedId: Long?, ledgers: List<LedgerRef>): Long? {
        val cashbooks = ledgers.filter { it.type == LedgerType.CASHBOOK }
        if (storedId != null && cashbooks.any { it.id == storedId }) return storedId
        return cashbooks.minWithOrNull(compareBy({ it.sortOrder }, { it.id }))?.id
    }
}
