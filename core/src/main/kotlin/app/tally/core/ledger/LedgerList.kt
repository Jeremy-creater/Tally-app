package app.tally.core.ledger

/** 一本账本在列表里的位置：id 和排序号。 */
data class LedgerSlot(val id: Long, val sortOrder: Int)

/** 删除一本账本的结果。 */
sealed interface LedgerDeleteResult {
    data class Deleted(val list: LedgerList) : LedgerDeleteResult

    /** 只剩这一本，不能删。 */
    data object LastLedger : LedgerDeleteResult

    /** 没有这本账本。 */
    data object NotFound : LedgerDeleteResult

    /** 这本开着账本密码（F22），没给密码：什么都没删，也不计错误次数。 */
    data object PinRequired : LedgerDeleteResult

    /** 给的账本密码不对：什么都没删，计一次错误。 */
    data object WrongPin : LedgerDeleteResult

    /** 这本的密码输错太多次，还要等 [remainingMs] 毫秒才能再试（F6-4）：什么都没删。 */
    data class Waiting(val remainingMs: Long) : LedgerDeleteResult
}

/**
 * 账本的排列顺序。不可变，每次操作返回新列表。始终满足：至少一本、id 不重复、
 * 排序号正好是 0..n-1；没被操作的账本彼此先后不变。
 */
class LedgerList private constructor(val ids: List<Long>) {
    init {
        require(ids.isNotEmpty()) { "至少要有一本账本" }
        require(ids.toSet().size == ids.size) { "账本 id 重复：$ids" }
    }

    val slots: List<LedgerSlot> get() = ids.mapIndexed { i, id -> LedgerSlot(id, i) }

    /** 新建的账本排在最后。 */
    fun append(id: Long): LedgerList {
        require(id !in ids) { "账本 $id 已存在" }
        return LedgerList(ids + id)
    }

    /** 把账本挪到第 [toIndex] 位；超出范围的位置夹到最前或最后。 */
    fun move(id: Long, toIndex: Int): LedgerList {
        require(id in ids) { "没有账本 $id" }
        val rest = ids - id
        val at = toIndex.coerceIn(0, rest.size)
        return LedgerList(rest.subList(0, at) + id + rest.subList(at, rest.size))
    }

    fun canDelete(id: Long): Boolean = id in ids && ids.size > 1

    fun delete(id: Long): LedgerDeleteResult = when {
        id !in ids -> LedgerDeleteResult.NotFound
        ids.size == 1 -> LedgerDeleteResult.LastLedger
        else -> LedgerDeleteResult.Deleted(LedgerList(ids - id))
    }

    /**
     * 删掉 [deleted] 之后该停在哪本（在删除前的列表上调用）：删的不是当前账本就不变；
     * 删的是当前账本就选紧随其后的一本，它是最后一本则选前一本。
     */
    fun afterDelete(current: Long, deleted: Long): Long {
        require(canDelete(deleted)) { "账本 $deleted 不能删" }
        require(current in ids) { "没有账本 $current" }
        if (current != deleted) return current
        val i = ids.indexOf(deleted)
        return if (i + 1 < ids.size) ids[i + 1] else ids[i - 1]
    }

    /** 打开 App 时进哪本：上次用的还在就进它，否则排第一的。 */
    fun startup(lastId: Long?): Long = if (lastId != null && lastId in ids) lastId else ids.first()

    override fun toString(): String = "LedgerList$ids"

    /** 两个列表顺序一样就相等（值语义，删除结果可以直接比较）。 */
    override fun equals(other: Any?): Boolean = other is LedgerList && other.ids == ids

    override fun hashCode(): Int = ids.hashCode()

    companion object {
        /** 按存下的排序号排（同号按 id），再重新编成 0..n-1。 */
        fun of(stored: List<LedgerSlot>): LedgerList =
            LedgerList(stored.sortedWith(compareBy({ it.sortOrder }, { it.id })).map { it.id })
    }
}
