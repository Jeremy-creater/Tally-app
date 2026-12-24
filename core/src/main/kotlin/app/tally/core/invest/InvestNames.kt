package app.tally.core.invest

/** 检查组合名、市场名的结果：可用的名字（已去掉首尾空白），或者哪里不行。 */
sealed interface InvestNameResult {
    data class Ok(val name: String) : InvestNameResult
    data object Blank : InvestNameResult
    data object TooLong : InvestNameResult
    data object Duplicate : InvestNameResult
}

/** 组合、市场、标的的名字和代码共用的检查：去首尾空白、按码点数长度、不分大小写查重。 */
internal object InvestNames {
    /**
     * 先去掉首尾空白（含全角空格、制表符）；全空白 → Blank；超过 [max] 个码点（一个表情算一个）→ TooLong；
     * 和 [others] 里 id 不是 [selfId] 的某个名字相同（不分大小写）→ Duplicate。
     */
    fun check(raw: String, max: Int, others: Map<Long, String>, selfId: Long?): InvestNameResult {
        val name = raw.trim()
        return when {
            name.isEmpty() -> InvestNameResult.Blank
            length(name) > max -> InvestNameResult.TooLong
            clashes(name, others, selfId) -> InvestNameResult.Duplicate
            else -> InvestNameResult.Ok(name)
        }
    }

    fun length(s: String): Int = s.codePointCount(0, s.length)

    /** [name] 已去掉空白；存着的名字也先去空白再比，空白的不算。 */
    fun clashes(name: String, others: Map<Long, String>, selfId: Long?): Boolean =
        others.any { (id, other) -> id != selfId && same(name, other) }

    fun same(a: String?, b: String?): Boolean {
        val x = a?.trim().orEmpty()
        return x.isNotEmpty() && x.equals(b?.trim().orEmpty(), ignoreCase = true)
    }
}
