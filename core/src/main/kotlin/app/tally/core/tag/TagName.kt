package app.tally.core.tag

/** 整理标签名的结果：整理后的名字，或者全是空白。 */
sealed interface TagNameResult {
    data class Ok(val name: String) : TagNameResult
    data object Blank : TagNameResult
}

object TagName {
    /**
     * 去掉首尾空白，中间连续的空白（含全角空格、制表符、换行）合成一个半角空格。
     * 全是空白时返回 [TagNameResult.Blank]。整理两次和整理一次结果相同。
     */
    fun normalize(raw: String): TagNameResult {
        val words = raw.split { it.isWhitespace() }
        return if (words.isEmpty()) TagNameResult.Blank else TagNameResult.Ok(words.joinToString(" "))
    }

    private inline fun String.split(isSeparator: (Char) -> Boolean): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        for (ch in this) {
            if (isSeparator(ch)) {
                if (sb.isNotEmpty()) { out += sb.toString(); sb.clear() }
            } else {
                sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }
}
