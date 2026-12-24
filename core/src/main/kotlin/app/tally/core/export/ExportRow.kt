package app.tally.core.export

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency

/**
 * 导出的一行（一笔账）。分类名已经查好：一级分类名放 [parentCategory]；
 * 账直接记在一级分类上时 [childCategory] 是空串。金额是整数分，汇率是乘以 1,000,000 后的整数。
 * [tags] 按给定顺序用“、”连起来；[id] 只用来在同一时刻的账之间定先后，不导出。
 */
data class ExportRow(
    val id: Long,
    val type: EntryType,
    val parentCategory: String,
    val childCategory: String,
    val cnyCents: Long,
    val currency: Currency,
    val originalCents: Long,
    val rateMicros: Long,
    val occurredAt: Long,
    val tags: List<String> = emptyList(),
    val note: String = "",
)
