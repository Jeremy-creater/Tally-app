package app.tally.core.export

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 几种 CSV 导出共用的写法：UTF-8 带 BOM、每行以 CRLF 结尾、按 RFC 4180 加引号、公式前缀防护、日期和时间的格式。 */
internal object CsvText {
    private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private const val CRLF = "\r\n"
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** 整个文件。[rows] 按给定顺序写；用户写的文字要先过 [userText]，引号在这里加。 */
    fun document(columns: List<String>, rows: List<List<String>>): ByteArray {
        val text = buildString {
            append(columns.joinToString(",")).append(CRLF)
            for (fields in rows) append(fields.joinToString(",") { quote(it) }).append(CRLF)
        }
        return ByteArrayOutputStream().apply {
            write(BOM)
            write(text.toByteArray(Charsets.UTF_8))
        }.toByteArray()
    }

    /** “日期”“时间”两列。 */
    fun dateAndTime(millis: Long, zone: ZoneId): List<String> {
        val at = Instant.ofEpochMilli(millis).atZone(zone)
        return listOf(DATE.format(at), TIME.format(at))
    }

    /** 公式防护：只看第一个字符。 */
    fun userText(s: String): String = if (s.isNotEmpty() && s[0] in "=+-@") "'$s" else s

    /** RFC 4180：含逗号、引号、回车或换行的字段整体加双引号，里面的双引号写两遍。 */
    private fun quote(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
