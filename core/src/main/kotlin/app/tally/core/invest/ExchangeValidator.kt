package app.tally.core.invest

import app.tally.core.money.MoneyResult

/** 记一笔（或改一笔）兑换时界面上填的内容，还没校验。[occurredAt] 是毫秒时间戳。 */
data class ExchangeDraft(
    val from: InvestCurrency?,
    val to: InvestCurrency?,
    val fromAmount: String,
    val toAmount: String,
    val occurredAt: Long,
    val channel: String = "",
    val note: String = "",
    /** 旧版本的“来源/去向在账本外”标记；0.12.0 起不再起作用（每笔兑换都动现金），新记的一律存 false。 */
    val fromExternal: Boolean = false,
    val toExternal: Boolean = false,
)

/** 出错的是哪一项。[CURRENCY] 管两个币种，[RATE] 是两边金额算出来的汇率。 */
enum class ExchangeField { CURRENCY, FROM_AMOUNT, TO_AMOUNT, TIME, CHANNEL, RATE }

sealed interface ExchangeError {
    data object NoCurrency : ExchangeError
    data object SameCurrency : ExchangeError

    /** 金额解析失败。 */
    data class Input(val error: InvestInputError) : ExchangeError
    data object FutureTime : ExchangeError
    data object ChannelTooLong : ExchangeError

    /** 按 6 位小数算是 0，或大到放不进整数（两边金额相差太大）。 */
    data object RateOutOfRange : ExchangeError
}

sealed interface ExchangeResult {
    /** 可以存：金额换成了分，时间截到分钟，渠道和备注去了首尾空白；id 是 0。 */
    data class Valid(val exchange: Exchange) : ExchangeResult

    /** 每个出错的项一条，全部列出。 */
    data class Invalid(val errors: Map<ExchangeField, ExchangeError>) : ExchangeResult
}

/**
 * 兑换的校验：两个币种不同；换出金额大于 0、最多 2 位小数、不超过 [ExchangeRate.FROM_MAX_MINOR]；换入金额大于 0、最多 8 位小数、不超过 [ExchangeRate.TO_MAX_E8]；
 * 时间不能晚于 [now]（调用方传账本时钟）；渠道最多 [MAX_CHANNEL] 个字；算出的汇率必须能存成大于 0 的整数。
 * 不抛异常。
 */
object ExchangeValidator {
    const val MAX_CHANNEL: Int = 20
    private const val MINUTE_MS: Long = 60_000L

    fun validate(draft: ExchangeDraft, now: Long): ExchangeResult {
        val errors = linkedMapOf<ExchangeField, ExchangeError>()
        val from = draft.from
        val to = draft.to
        if (from == null || to == null) {
            errors[ExchangeField.CURRENCY] = ExchangeError.NoCurrency
        } else if (from == to) {
            errors[ExchangeField.CURRENCY] = ExchangeError.SameCurrency
        }
        val fromMinor = amount(draft.fromAmount, FeeParser.SCALE, ExchangeRate.FROM_MAX_MINOR, ExchangeField.FROM_AMOUNT, errors)
        val toE8 = amount(draft.toAmount, ExchangeRate.TO_SCALE, ExchangeRate.TO_MAX_E8, ExchangeField.TO_AMOUNT, errors)
        if (draft.occurredAt > now) errors[ExchangeField.TIME] = ExchangeError.FutureTime
        val channel = draft.channel.trim()
        if (InvestNames.length(channel) > MAX_CHANNEL) errors[ExchangeField.CHANNEL] = ExchangeError.ChannelTooLong
        if (from != null && to != null && from != to && fromMinor != null && toE8 != null) {
            val rate = ExchangeRate.compute(from, fromMinor, to, toE8)
            if (rate == null || rate == 0L) errors[ExchangeField.RATE] = ExchangeError.RateOutOfRange
        }

        if (errors.isNotEmpty()) return ExchangeResult.Invalid(errors)
        return ExchangeResult.Valid(
            Exchange(
                id = 0,
                occurredAt = draft.occurredAt - Math.floorMod(draft.occurredAt, MINUTE_MS),
                from = from!!,
                fromMinor = fromMinor!!,
                to = to!!,
                toE8 = toE8!!,
                channel = channel,
                note = draft.note.trim(),
                fromExternal = draft.fromExternal,
                toExternal = draft.toExternal,
            ),
        )
    }

    private fun amount(
        text: String,
        scale: Int,
        cap: Long,
        field: ExchangeField,
        errors: MutableMap<ExchangeField, ExchangeError>,
    ): Long? =
        when (val r = InvestDecimal.parsePositive(text, scale, cap)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> null.also { errors[field] = ExchangeError.Input(r.error) }
        }
}
