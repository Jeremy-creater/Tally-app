package app.tally.core.safety

/**
 * 在发布包（APK）各个条目的字节里找“构建机痕迹”：用户目录、用户名、git 邮箱，以及 `/Users/`、`/home/`。
 * 每个检查字符串按 UTF-8 和 UTF-16LE（资源表里的字符串可能是 UTF-16）两种编码各找一遍。
 * 空白的检查字符串一律丢弃，否则它会“匹配一切”。
 */
object ApkScanner {
    /** 某个条目里出现了某个检查字符串。 */
    data class Hit(val entry: String, val needle: String)

    /** 不管是谁的电脑都不该出现在安装包里的路径开头。 */
    val FIXED_NEEDLES: List<String> = listOf("/Users/", "/home/")

    /** 单独的用户名至少要这么长才拿来找，太短的名字（如 "bo"）会误报。 */
    const val MIN_BARE_USER_NAME = 3

    /** 由运行时读到的 user.home、user.name、git 邮箱拼出检查字符串；空白的丢弃，重复的去掉。 */
    fun needles(userHome: String?, userName: String?, gitEmail: String?): List<String> {
        val name = userName?.trim().orEmpty().takeIf { it.length >= MIN_BARE_USER_NAME }
        return (FIXED_NEEDLES + listOfNotNull(userHome?.trim(), name, gitEmail?.trim()))
            .filter { it.isNotBlank() }
            .distinct()
    }

    /** 按条目顺序、再按检查字符串顺序列出命中；每个（条目，检查字符串）最多一条。 */
    fun scan(entries: Map<String, ByteArray>, needles: List<String>): List<Hit> {
        val usable = needles.filter { it.isNotBlank() }.distinct()
        return entries.flatMap { (entry, bytes) ->
            usable.filter { firstMatch(bytes, it) != null }.map { Hit(entry, it) }
        }
    }

    /** 命中位置附近的可读文字，给人看是哪段内容；找不到时返回空串。 */
    fun context(bytes: ByteArray, needle: String, radius: Int = 40): String {
        val utf8 = needle.toByteArray(Charsets.UTF_8)
        val at = indexOf(bytes, utf8)
        if (at >= 0) {
            var runStart = at
            while (runStart > 0 && printable(bytes[runStart - 1])) runStart--
            var runEnd = at + utf8.size
            while (runEnd < bytes.size && printable(bytes[runEnd])) runEnd++
            val start = maxOf(runStart, at - radius)
            val end = minOf(runEnd, start + utf8.size + 2 * radius)
            return String(bytes, start, end - start, Charsets.US_ASCII)
        }
        val utf16 = needle.toByteArray(Charsets.UTF_16LE)
        val at16 = indexOf(bytes, utf16)
        if (at16 < 0) return ""
        val start = maxOf(0, at16 - 2 * radius) and 1.inv()
        val end = minOf(bytes.size, at16 + utf16.size + 2 * radius)
        return String(bytes, start, end - start, Charsets.UTF_16LE).map { if (it in ' '..'~') it else '.' }.joinToString("")
    }

    private fun printable(b: Byte): Boolean = b in 0x20..0x7E

    private fun firstMatch(bytes: ByteArray, needle: String): Int? =
        listOf(Charsets.UTF_8, Charsets.UTF_16LE)
            .map { indexOf(bytes, needle.toByteArray(it)) }
            .firstOrNull { it >= 0 }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        val first = needle[0]
        outer@ for (i in 0..haystack.size - needle.size) {
            if (haystack[i] != first) continue
            for (j in 1 until needle.size) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
