package app.tally.core.invest

import app.tally.core.money.MoneyResult

/** 记一笔（或改一笔）时界面上填的内容，还没校验。[occurredAt] 是毫秒时间戳。 */
data class TradeDraft(
    val type: TradeType,
    val securityId: Long?,
    val quantity: String,
    val price: String,
    val fee: String,
    val occurredAt: Long,
    /** 备注（F12-3）。null = 不动原来的备注（新记的就是空）。 */
    val note: String? = null,
    /** 期初持仓的成本总额，或现金分红的到账金额（元，最多 2 位小数）；其他类型不看。 */
    val gross: String = "",
    /** 期初持仓按“单价 × 数量”填（F14-7）；false = 按成本总额填。 */
    val openingByUnitPrice: Boolean = false,
)

/** 出错的是哪一项。[GROSS] 是“数量 × 价格”算出来的成交额。 */
enum class TradeDraftField { SECURITY, QUANTITY, PRICE, FEE, TIME, GROSS }

/** 一项为什么不行。 */
sealed interface TradeDraftError {
    data object NoSecurity : TradeDraftError
    data object FutureTime : TradeDraftError

    /** 数量、价格、手续费解析失败。 */
    data class Input(val error: InvestInputError) : TradeDraftError

    /** 成交额太小、太大，或卖出手续费超过成交额。 */
    data class Amount(val error: TradeAmountError) : TradeDraftError
}

/** 一项的错误和给用户看的中文提示。 */
data class TradeDraftProblem(val error: TradeDraftError, val message: String)

sealed interface TradeDraftResult {
    /** 可以存：数量、价格、费用都已换成整数，时间截到分钟。份额分红的价格、费用、金额都是 0；现金分红的数量、价格、费用都是 0，金额在 [TradeAmounts.gross]。 */
    data class Valid(
        val type: TradeType,
        val securityId: Long,
        val qtyE8: Long,
        val priceE8: Long,
        val feeMinor: Long,
        val amounts: TradeAmounts,
        val occurredAt: Long,
        val note: String? = null,
    ) : TradeDraftResult

    /** 每个出错的项一条，全部列出（L8/C12）。 */
    data class Invalid(val errors: Map<TradeDraftField, TradeDraftProblem>) : TradeDraftResult
}

/**
 * 记一笔前的校验（F12-3、F12-11，L8/C12）：用 [QuantityParser]、[PriceParser]、[FeeParser] 和 [TradeMath] 拼起来，
 * 每个出错的项都报，一项一条。分红不看价格；手续费仍要能解析，但存成 0（L1：改成分红会清空价格和手续费）。
 * 成交额的错（太小、太大）只在数量和价格都能解析时才报；“手续费超过成交额”还要求手续费能解析，记在手续费上。
 * 时间不能晚于 [now]（调用方传账本时钟），存的时间截到分钟。不抛异常。
 */
object TradeDraftValidator {
    private const val MINUTE_MS: Long = 60_000L

    fun validate(draft: TradeDraft, now: Long): TradeDraftResult {
        val errors = linkedMapOf<TradeDraftField, TradeDraftProblem>()
        fun report(field: TradeDraftField, error: TradeDraftError) {
            errors[field] = TradeDraftProblem(error, message(field, error, draft.type))
        }

        if (draft.securityId == null) report(TradeDraftField.SECURITY, TradeDraftError.NoSecurity)
        if (draft.type == TradeType.CASH_DIVIDEND) return validateCashDividend(draft, now, errors, ::report)
        val qty = parsed(QuantityParser.parse(draft.quantity), TradeDraftField.QUANTITY, ::report)
        val opening = draft.type == TradeType.OPENING
        val price = if (draft.type == TradeType.DIVIDEND || opening) 0L else parsed(PriceParser.parse(draft.price), TradeDraftField.PRICE, ::report)
        val fee = parsed(FeeParser.parse(draft.fee), TradeDraftField.FEE, ::report)
        if (draft.occurredAt > now) report(TradeDraftField.TIME, TradeDraftError.FutureTime)

        if (opening) return validateOpening(draft, qty, fee, errors, ::report)

        var amounts: TradeAmounts? = null
        if (qty != null && price != null && draft.type != TradeType.DIVIDEND) {
            val gross = TradeMath.gross(qty, price)
            if (gross is MoneyResult.Err) report(TradeDraftField.GROSS, TradeDraftError.Amount(gross.error))
        }
        if (qty != null && price != null && fee != null && TradeDraftField.GROSS !in errors) {
            when (val r = TradeMath.amounts(draft.type, qty, price, fee)) {
                is TradeAmountsResult.Ok -> amounts = r.amounts
                is TradeAmountsResult.Err -> report(TradeDraftField.FEE, TradeDraftError.Amount(r.error))
            }
        }

        if (errors.isNotEmpty() || amounts == null) return TradeDraftResult.Invalid(errors)
        return TradeDraftResult.Valid(
            type = draft.type,
            securityId = draft.securityId!!,
            qtyE8 = qty!!,
            priceE8 = price!!,
            feeMinor = if (draft.type == TradeType.DIVIDEND) 0L else fee!!,
            amounts = amounts,
            occurredAt = draft.occurredAt - Math.floorMod(draft.occurredAt, MINUTE_MS),
            note = draft.note?.trim(),
        )
    }

    /** 现金分红：只看到账金额和时间；数量、价格、费用框里留着什么都不看。 */
    private fun validateCashDividend(
        draft: TradeDraft,
        now: Long,
        errors: MutableMap<TradeDraftField, TradeDraftProblem>,
        report: (TradeDraftField, TradeDraftError) -> Unit,
    ): TradeDraftResult {
        if (draft.occurredAt > now) report(TradeDraftField.TIME, TradeDraftError.FutureTime)
        val gross = when (val r = parseGross(draft.gross)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> null.also { report(TradeDraftField.GROSS, TradeDraftError.Input(r.error)) }
        }
        if (errors.isNotEmpty() || gross == null) return TradeDraftResult.Invalid(errors)
        return TradeDraftResult.Valid(
            type = TradeType.CASH_DIVIDEND,
            securityId = draft.securityId!!,
            qtyE8 = 0,
            priceE8 = 0,
            feeMinor = 0,
            amounts = TradeAmounts(gross, 0, 0),
            occurredAt = draft.occurredAt - Math.floorMod(draft.occurredAt, MINUTE_MS),
            note = draft.note?.trim(),
        )
    }

    /** 期初持仓：不看价格；成本总额必填且 > 0；显示价 = 成本 ÷ 数量，放不进整数时报在成本上。 */
    private fun validateOpening(
        draft: TradeDraft,
        qty: Long?,
        fee: Long?,
        errors: MutableMap<TradeDraftField, TradeDraftProblem>,
        report: (TradeDraftField, TradeDraftError) -> Unit,
    ): TradeDraftResult {
        val gross = if (draft.openingByUnitPrice) unitPriceGross(draft, qty, report) else when (val r = parseGross(draft.gross)) {
            is MoneyResult.Ok -> r.value
            is MoneyResult.Err -> null.also { report(TradeDraftField.GROSS, TradeDraftError.Input(r.error)) }
        }
        val grossField = if (draft.openingByUnitPrice) TradeDraftField.PRICE else TradeDraftField.GROSS
        var amounts: TradeAmounts? = null
        var price = 0L
        if (qty != null && gross != null && fee != null) {
            when (val r = TradeMath.amounts(TradeType.OPENING, qty, 0, fee, gross)) {
                is TradeAmountsResult.Ok -> amounts = r.amounts
                is TradeAmountsResult.Err -> report(grossField, TradeDraftError.Amount(r.error))
            }
            if (amounts != null) {
                val p = TradeMath.displayPriceE8(qty, gross)
                if (p == null) report(TradeDraftField.GROSS, TradeDraftError.Amount(TradeAmountError.DisplayPriceOverflow)) else price = p
            }
        }
        if (errors.isNotEmpty() || amounts == null) return TradeDraftResult.Invalid(errors)
        return TradeDraftResult.Valid(
            type = TradeType.OPENING,
            securityId = draft.securityId!!,
            qtyE8 = qty!!,
            priceE8 = price,
            feeMinor = fee!!,
            amounts = amounts,
            occurredAt = draft.occurredAt - Math.floorMod(draft.occurredAt, MINUTE_MS),
            note = draft.note?.trim(),
        )
    }

    /** 单价模式（F14-7）：价格最多 8 位小数，成本 = 数量 × 价格半入到分；错误记在价格上。不看成本总额的文字。 */
    private fun unitPriceGross(
        draft: TradeDraft,
        qty: Long?,
        report: (TradeDraftField, TradeDraftError) -> Unit,
    ): Long? {
        val parsedPrice = PriceParser.parse(draft.price).let { r ->
            // 和成本总额一致：负数报“不能是负数”，不报“要大于 0”。
            if (r is MoneyResult.Err && r.error == InvestInputError.NotPositive && draft.price.trim().startsWith('-')) {
                MoneyResult.Err(InvestInputError.Negative)
            } else r
        }
        val price = parsed(parsedPrice, TradeDraftField.PRICE, report) ?: return null
        if (qty == null) return null
        return when (val g = TradeMath.gross(qty, price)) {
            is MoneyResult.Ok -> g.value
            is MoneyResult.Err -> null.also { report(TradeDraftField.PRICE, TradeDraftError.Amount(g.error)) }
        }
    }

    /** 成本总额：元，最多 2 位小数，> 0，最多 [TradeMath.GROSS_MAX] 分；负数报 Negative。 */
    private fun parseGross(text: String): MoneyResult<InvestInputError> =
        when (val r = InvestDecimal.parsePositive(text, FeeParser.SCALE, TradeMath.GROSS_MAX)) {
            is MoneyResult.Err ->
                if (r.error == InvestInputError.NotPositive && text.trim().startsWith('-')) MoneyResult.Err(InvestInputError.Negative) else r
            else -> r
        }

    private fun parsed(
        r: MoneyResult<InvestInputError>,
        field: TradeDraftField,
        report: (TradeDraftField, TradeDraftError) -> Unit,
    ): Long? = when (r) {
        is MoneyResult.Ok -> r.value
        is MoneyResult.Err -> null.also { report(field, TradeDraftError.Input(r.error)) }
    }

    /** 给用户看的提示（还没定稿的建议文案，见测试矩阵 M7-7.10）。 */
    private fun message(field: TradeDraftField, error: TradeDraftError, type: TradeType): String = when (error) {
        TradeDraftError.NoSecurity -> "请选标的"
        TradeDraftError.FutureTime -> "时间不能晚于现在"
        is TradeDraftError.Amount -> when (error.error) {
            TradeAmountError.GrossTooSmall -> "成交额不到 0.01"
            TradeAmountError.GrossOverCap -> "成交额太大"
            TradeAmountError.DisplayPriceOverflow -> "成本相对数量太大"
            TradeAmountError.FeeExceedsGross -> "手续费不能超过成交额"
        }
        is TradeDraftError.Input -> inputMessage(label(field, type), scale(field), error.error)
    }

    /** 填现价时价格不合格的提示，和记一笔页成交价的说法一样。 */
    fun priceMessage(error: InvestInputError): String = inputMessage("价格", PriceParser.SCALE, error)

    private fun label(field: TradeDraftField, type: TradeType): String = when (field) {
        TradeDraftField.QUANTITY -> "数量"
        TradeDraftField.PRICE -> "价格"
        TradeDraftField.GROSS -> if (type == TradeType.CASH_DIVIDEND) "金额" else "成本"
        else -> "手续费"
    }

    private fun scale(field: TradeDraftField): Int = when (field) {
        TradeDraftField.QUANTITY -> QuantityParser.SCALE
        TradeDraftField.PRICE -> PriceParser.SCALE
        else -> FeeParser.SCALE
    }

    private fun inputMessage(label: String, scale: Int, error: InvestInputError): String = when (error) {
        InvestInputError.Empty -> "请填$label"
        InvestInputError.NotPositive -> "${label}要大于 0"
        InvestInputError.Negative -> "${label}不能是负数"
        InvestInputError.TooManyDecimals -> "${label}最多 $scale 位小数"
        InvestInputError.NotANumber -> "${label}要填数字"
        InvestInputError.OverCap -> "${label}太大"
    }
}
