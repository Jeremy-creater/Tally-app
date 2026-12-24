package app.tally.core.invest

import app.tally.core.money.MoneyResult

/** 批量填现价的一行。[lastE8] 是用来比较的上次价，没有是 null；[text] 是输入框里的字。 */
data class PriceBatchRow(val securityId: Long, val lastE8: Long?, val text: String)

data class PriceToSave(val securityId: Long, val priceE8: Long)

/**
 * - [toSave]：按输入顺序，只含填了的项；只要有一项不合格就是空的。
 * - [changeBp]：相对上次价的涨跌（万分之一，0.5 远离 0）；合格且有上次价的项才有。
 * - [errors]：不合格的项和原因。
 * - [filled]：填了（非空白）的项数，含不合格的。
 */
data class PriceBatchResult(
    val toSave: List<PriceToSave>,
    val changeBp: Map<Long, Long>,
    val errors: Map<Long, InvestInputError>,
    val filled: Int,
    val canSave: Boolean,
)

object PriceBatch {
    fun evaluate(rows: List<PriceBatchRow>): PriceBatchResult {
        val valid = mutableListOf<PriceToSave>()
        val changeBp = mutableMapOf<Long, Long>()
        val errors = mutableMapOf<Long, InvestInputError>()
        val filled = rows.filter { it.text.isNotBlank() }
        for (row in filled) {
            when (val parsed = PriceParser.parse(row.text)) {
                is MoneyResult.Err -> errors[row.securityId] = parsed.error
                is MoneyResult.Ok -> {
                    valid += PriceToSave(row.securityId, parsed.value)
                    val last = row.lastE8 ?: continue
                    // 和收益率同一个算法：差价 × 10000 / 上次价；上次价不是正数时不给涨跌。
                    InvestRounding.returnBp(parsed.value - last, last)?.let { changeBp[row.securityId] = it }
                }
            }
        }
        val toSave = if (errors.isEmpty()) valid else emptyList()
        return PriceBatchResult(toSave, changeBp, errors, filled.size, canSave = toSave.isNotEmpty())
    }
}
