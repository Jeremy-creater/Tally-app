package app.tally.core.export

import app.tally.core.money.Currency
import app.tally.core.stats.FDec
import app.tally.core.stats.StatEntry

/** 测试用：把统计用的假账（F-DEC、随机生成）转成导出行，分类名从默认分类表查。 */
object ExportFixtures {
    private val byId = FDec.categories.associateBy { it.id }

    fun row(e: StatEntry): ExportRow {
        val c = byId.getValue(e.categoryId)
        val parent = c.parentId?.let { byId.getValue(it) }
        return ExportRow(
            id = e.id,
            type = e.type,
            parentCategory = parent?.name ?: c.name,
            childCategory = if (parent == null) "" else c.name,
            cnyCents = e.cnyCents,
            currency = Currency.CNY,
            originalCents = e.cnyCents,
            rateMicros = 1_000_000,
            occurredAt = e.occurredAt,
            tags = e.tags.sorted(),
            note = e.note,
        )
    }
}

/** 测试端的 RFC 4180 读取器：和被测代码无关，自己按标准解析，用来检查导出能被正确读回。 */
object Rfc4180 {
    /** 解析整段文本（不含 BOM）为行，每行是字段列表。要求每行以 CRLF 结尾。 */
    fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var fields = mutableListOf<String>()
        val field = StringBuilder()
        var i = 0
        var quoted = false
        var fieldStart = true
        while (i < text.length) {
            val ch = text[i]
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"'); i += 2; continue
                    }
                    quoted = false; i++; continue
                }
                field.append(ch); i++; continue
            }
            when {
                ch == '"' && fieldStart -> { quoted = true; fieldStart = false; i++ }
                ch == '"' -> error("bare quote inside unquoted field at $i")
                ch == ',' -> { fields.add(field.toString()); field.clear(); fieldStart = true; i++ }
                ch == '\r' -> {
                    require(i + 1 < text.length && text[i + 1] == '\n') { "CR without LF at $i" }
                    fields.add(field.toString()); field.clear(); rows.add(fields); fields = mutableListOf()
                    fieldStart = true; i += 2
                }
                ch == '\n' -> error("bare LF outside quotes at $i")
                else -> { field.append(ch); fieldStart = false; i++ }
            }
        }
        require(!quoted) { "unterminated quote" }
        require(field.isEmpty() && fields.isEmpty()) { "last row not terminated by CRLF" }
        return rows
    }
}
