package app.tally.core.invest

import app.tally.core.money.MoneyResult

/** 记一笔（或改一笔）资金时界面上填的内容，还没校验。 */
data class CashDraft(
    val kind: CashKind,
    val currency: InvestCurrency?,
    val amount: String,
    val occurredAt: Long,
    val channel: String = "",
    val note: String = "",
)

enum class CashField { CURRENCY, AMOUNT, TIME, CHANNEL }

sealed interface CashError {
    data object NoCurrency : CashError
    data class Input(val error: InvestInputError) : CashError
    data object FutureTime : CashError
    data object ChannelTooLong : CashError
}

sealed interface CashResult {
    /** 可以存：金额换成了放大 1e8 的整数，时间截到分钟，渠道和备注去了首尾空白；id 是 0。 */
    data class Valid(val entry: CashEntry) : CashResult

    data class Invalid(val errors: Map<CashField, CashError>) : CashResult
}

/**
 * 资金记录的校验：要选币种；金额大于 0、最多 8 位小数、不超过 [ExchangeRate.TO_MAX_E8]（10 亿）；
 * 时间不能晚于 [now]；渠道最多 [ExchangeValidator.MAX_CHANNEL] 个字。不抛异常。
 */
object CashValidator {
    private const val MINUTE_MS: Long = 60_000L

    fun validate(draft: CashDraft, now: Long): CashResult {
        val errors = linkedMapOf<CashField, CashError>()
        if (draft.currency == null) errors[CashField.CURRENCY] = CashError.NoCurrency
        val amount = when (val r = InvestDecimal.parsePositive(draft.amount, ExchangeRate.TO_SCALE, ExchangeRate.TO_MAX_E8)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> null.also { errors[CashField.AMOUNT] = CashError.Input(r.error) }
        }
        if (draft.occurredAt > now) errors[CashField.TIME] = CashError.FutureTime
        val channel = draft.channel.trim()
        if (InvestNames.length(channel) > ExchangeValidator.MAX_CHANNEL) errors[CashField.CHANNEL] = CashError.ChannelTooLong
        if (errors.isNotEmpty()) return CashResult.Invalid(errors)
        return CashResult.Valid(
            CashEntry(
                id = 0,
                occurredAt = draft.occurredAt - Math.floorMod(draft.occurredAt, MINUTE_MS),
                kind = draft.kind,
                currency = draft.currency!!,
                amountE8 = amount!!,
                channel = channel,
                note = draft.note.trim(),
            ),
        )
    }
}
