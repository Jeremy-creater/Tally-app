package app.tally.core.ledger

/** 检查账本名的结果：可用的名字（已去掉首尾空白），或者哪里不行。 */
sealed interface LedgerNameResult {
    data class Ok(val name: String) : LedgerNameResult
    data object Blank : LedgerNameResult
    data object TooLong : LedgerNameResult
    data object Duplicate : LedgerNameResult
}

object LedgerName {
    /** 最长字数，按用户看到的字符（Unicode 码点）数，一个表情算一个。 */
    const val MAX_LENGTH = 12

    /**
     * 检查账本名。先去掉首尾空白（含全角空格、制表符）；全空白 → [LedgerNameResult.Blank]；
     * 超过 [MAX_LENGTH] 个字 → [LedgerNameResult.TooLong]；和别的账本同名（忽略大小写）→
     * [LedgerNameResult.Duplicate]。[ledgers] 是全部账本 id → 名字；[selfId] 是正在改名的那本，
     * 不和自己比，所以改成自己原名（换大小写也行）可以通过。
     */
    fun validate(raw: String, ledgers: Map<Long, String>, selfId: Long? = null): LedgerNameResult {
        val name = raw.trim()
        if (name.isEmpty()) return LedgerNameResult.Blank
        if (name.codePointCount(0, name.length) > MAX_LENGTH) return LedgerNameResult.TooLong
        val clash = ledgers.any { (id, other) -> id != selfId && other.trim().equals(name, ignoreCase = true) }
        return if (clash) LedgerNameResult.Duplicate else LedgerNameResult.Ok(name)
    }
}
