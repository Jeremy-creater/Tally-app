package app.tally.core.export

import app.tally.core.entry.EntryType
import app.tally.core.money.AmountFormatter
import app.tally.core.money.Currency
import app.tally.core.money.RateParser
import java.time.ZoneId

/**
 * 把账目导出成 CSV（给 Excel / Numbers 打开）：UTF-8 带 BOM、每行以 CRLF 结尾、按 RFC 4180 加引号。
 * 行按发生时间从早到晚，同一时刻按 id 从小到大，所以输出和输入顺序无关。
 * 用户自己写的文字（分类名、标签、备注）开头是 = + - @ 时前面加一个 '，防止表格软件当成公式执行。
 */
object CsvExporter {
    val COLUMNS: List<String> = listOf("日期", "时间", "类型", "一级分类", "二级分类", "金额(元)", "币种", "原币金额", "汇率", "标签", "备注")

    private val ORDER: Comparator<ExportRow> = compareBy<ExportRow> { it.occurredAt }.thenBy { it.id }

    fun export(rows: List<ExportRow>, zone: ZoneId): ByteArray =
        CsvText.document(COLUMNS, rows.sortedWith(ORDER).map { fields(it, zone) })

    private fun fields(r: ExportRow, zone: ZoneId): List<String> {
        val foreign = r.currency != Currency.CNY
        return CsvText.dateAndTime(r.occurredAt, zone) + listOf(
            typeLabel(r.type),
            CsvText.userText(r.parentCategory),
            CsvText.userText(r.childCategory),
            AmountFormatter.formatCents(r.cnyCents),
            currencyLabel(r.currency),
            if (foreign) AmountFormatter.formatCents(r.originalCents) else "",
            if (foreign) RateParser.formatRate(r.rateMicros) else "",
            CsvText.userText(r.tags.joinToString("、")),
            CsvText.userText(r.note),
        )
    }

    private fun typeLabel(t: EntryType): String = when (t) {
        EntryType.EXPENSE -> "支出"
        EntryType.INCOME -> "收入"
    }

    private fun currencyLabel(c: Currency): String = when (c) {
        Currency.CNY -> "人民币"
        Currency.USD -> "美元"
        Currency.USDT -> "USDT"
        Currency.USDC -> "USDC"
    }
}
