package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.PreviewResult
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeDraftProblem
import app.tally.core.invest.TradeDraftResult
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeEditResult
import app.tally.core.invest.TradePreview
import app.tally.core.invest.TradeType
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.InvestTradeEntity
import app.tally.data.invest.SecurityResult
import app.tally.data.invest.TradeResult
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 记一笔页正在填的一项。 */
enum class TradeField { QUANTITY, PRICE, FEE, COST, AMOUNT }

/** 记一笔页可选的标的；[trades] 是它现在的全部交易（算预览用）。 */
data class SecurityChoice(val id: Long, val name: String, val code: String, val trades: List<Trade>) {
    /** 提示里数量后面的单位：代码；纯数字的代码（ETF、股票）说“份”，没填代码用名称。 */
    val unit: String
        get() = when {
            code.isEmpty() -> name
            code.all { it in '0'..'9' } -> "份"
            else -> code
        }
    val isEtf: Boolean get() = InvestFormat.isEtf(name, code)
}

/** 记一笔页可选的组合和它下面的标的。 */
data class PortfolioChoice(val id: Long, val name: String, val currency: InvestCurrency, val securities: List<SecurityChoice>)

/** “＋ 新标的”的小表单。 */
data class NewSecurityUi(val name: String = "", val code: String = "", val message: String? = null, val saving: Boolean = false)

data class TradeEntryUi(
    val session: Int = -1,
    /** 改哪一笔；null 是新记。 */
    val editingId: Long? = null,
    /** 改交易时只能选这个币种的组合（L2）；新记为 null。 */
    val editCurrency: InvestCurrency? = null,
    val loaded: Boolean = false,
    val portfolios: List<PortfolioChoice> = emptyList(),
    val portfolioId: Long? = null,
    val securityId: Long? = null,
    val type: TradeType = TradeType.BUY,
    val quantity: String = "",
    val price: String = "",
    val fee: String = "",
    /** 期初持仓的成本总额（元，不含手续费）；其他类型不用。 */
    val cost: String = "",
    /** 现金分红的到账金额（元）；和 [cost] 分开存，换类型时两边不串。 */
    val amount: String = "",
    val note: String = "",
    val occurredAt: Long = 0,
    val timeText: String = "",
    val field: TradeField = TradeField.QUANTITY,
    val message: String? = null,
    val timeError: String? = null,
    /** 保存被拒时，每一项自己的错误提示（数量、成本、手续费、成交价）。 */
    val fieldErrors: Map<TradeField, String> = emptyMap(),
    /** 补录早于期初时的软提醒（不挡保存）；没有是 null。 */
    val laterOpeningWarning: String? = null,
    val saving: Boolean = false,
    val confirmDelete: Boolean = false,
    val newSecurity: NewSecurityUi? = null,
    /** 期初页现在是不是按成本价（单价）填（F14-7，新记默认是）；false 是按总额填，改已有期初时从总额开始。 */
    val openingByUnitPrice: Boolean = true,
) {
    /** 期初页的手续费提示：券商 App 的成本价通常已含手续费，这时手续费留空；其他类型没有。 */
    val feeHint: String?
        get() = if (type == TradeType.OPENING) {
            "券商 App 里的成本价通常已含手续费：已含时“累计手续费”留空（不填），否则会重复算。" +
                "想留底就把手续费写在备注里，如“累计手续费 5.13，已含在成本价里”。"
        } else {
            null
        }

    /** 期初保存后会从现金里扣的钱（成本 + 手续费）：“现金 −¥3,005.00”；算不出来或不是期初是 null。 */
    val cashLine: String?
        get() {
            if (type != TradeType.OPENING) return null
            val cash = total ?: return null
            val currency = portfolio?.currency ?: return null
            return "现金 −${InvestFormat.plain(cash, currency)}"
        }

    val choosable: List<PortfolioChoice>
        get() = if (editCurrency == null) portfolios else portfolios.filter { it.currency == editCurrency }

    val portfolio: PortfolioChoice? get() = portfolios.firstOrNull { it.id == portfolioId }

    val security: SecurityChoice? get() = portfolio?.securities?.firstOrNull { it.id == securityId }

    /** 读完了、没有正在写：可以保存或删除。 */
    val canSave: Boolean get() = loaded && !saving

    fun value(f: TradeField): String = when (f) {
        TradeField.QUANTITY -> quantity
        TradeField.PRICE -> price
        TradeField.FEE -> fee
        TradeField.COST -> cost
        TradeField.AMOUNT -> amount
    }

    /** 这个类型要填的项：份额分红只填数量（不花钱）；现金分红只填到账金额；期初填成本价（单价），或切到按总额填成本总额。 */
    val fields: List<TradeField>
        get() = when (type) {
            TradeType.DIVIDEND -> listOf(TradeField.QUANTITY)
            TradeType.CASH_DIVIDEND -> listOf(TradeField.AMOUNT)
            TradeType.OPENING ->
                listOf(TradeField.QUANTITY, if (openingByUnitPrice) TradeField.PRICE else TradeField.COST, TradeField.FEE)
            else -> listOf(TradeField.QUANTITY, TradeField.PRICE, TradeField.FEE)
        }

    fun draft() = TradeDraft(
        type, securityId, quantity, price, fee, occurredAt, note,
        gross = if (type == TradeType.CASH_DIVIDEND) amount else cost,
        openingByUnitPrice = openingByUnitPrice,
    )

    /** 期初：成本 ÷ 数量算出来的显示价，只用来看；还算不出来或不是期初是 null。 */
    val displayPrice: String?
        get() {
            if (type != TradeType.OPENING || openingByUnitPrice) return null
            val v = parsed() ?: return null
            return "算出的成本价 ${InvestFormat.price(v.priceE8, security?.isEtf ?: false)}（成本 ÷ 数量，只用来显示）"
        }

    /** 填的内容够算金额时的整数结果；时间这里不查（保存时仓库按账本时钟查）。 */
    private fun parsed(): TradeDraftResult.Valid? =
        TradeDraftValidator.validate(draft().copy(securityId = securityId ?: 0), Long.MAX_VALUE) as? TradeDraftResult.Valid

    /** 合计花费（买入、期初：成本加手续费）或合计拿回（卖出），组合币种；还算不出来、现金分红（没有合计）是 null。 */
    val total: Long?
        get() = if (type == TradeType.CASH_DIVIDEND) {
            null
        } else {
            parsed()?.amounts?.let { if (type == TradeType.SELL) it.proceeds else it.cost }
        }

    /** “买入后：持仓 … 份 · 摊薄成本 …（原 …）”；还算不出来、或者会卖超时是 null（卖超在保存时提示）。 */
    val preview: String?
        get() {
            val s = security ?: return null
            val v = parsed() ?: return null
            val trade = Trade(editingId ?: TradePreview.NEW_ID, s.id, v.type, v.occurredAt, v.qtyE8, v.priceE8, v.feeMinor, v.amounts.gross)
            val result = try {
                TradePreview.after(s.trades, trade)
            } catch (e: ArithmeticException) {
                return null // 数量加起来超出整数范围，保存时同样存不了
            }
            val p = (result as? PreviewResult.Ok)?.preview ?: return null
            val verb = when (type) {
                TradeType.BUY -> "买入"
                TradeType.SELL -> "卖出"
                TradeType.DIVIDEND -> "分红"
                TradeType.OPENING -> "记入"
                TradeType.CASH_DIVIDEND -> "现金分红"
            }
            val opening = type == TradeType.OPENING
            val cost = p.dilutedCostE8?.let { after ->
                val before = if (opening) "" else p.beforeDilutedCostE8?.let { "（原 ${InvestFormat.price(it, s.isEtf)}）" }.orEmpty()
                " · 摊薄成本 ${InvestFormat.price(after, s.isEtf)}$before"
            }.orEmpty()
            val net = if (opening) portfolio?.let { " · 净投入 ${InvestFormat.plain(p.netInvestedMinor, it.currency)}" }.orEmpty() else ""
            return "${verb}后：持仓 ${InvestFormat.quantity(p.qtyE8)} 份$net$cost"
        }
}

/**
 * 记一笔页（F12-9）：买入/卖出/分红，选组合、标的、时间，用自带键盘填数量、成交价、手续费，可填备注；
 * 也用来改、删已有的一笔。检查都交给仓库，时间用账本的时钟 [clock]。
 * 保存进行中再点不会再写一笔（L3），被拒绝后可以改了再存（L12）。
 * 仓库抛异常（比如要改的东西在别处删掉了）只显示提示，不崩。
 */
class InvestTradeEntryViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(TradeEntryUi())
    val state: StateFlow<TradeEntryUi> = _state.asStateFlow()

    /** 每次点 ＋ 是新的 [session]：清空重填。[tradeId] 不为 null 是改这一笔。 */
    fun open(session: Int, tradeId: Long? = null) {
        if (_state.value.session == session) return
        val now = clock()
        _state.value = TradeEntryUi(session = session, editingId = tradeId).at(now - Math.floorMod(now, MINUTE_MS))
        viewModelScope.launch {
            try {
                load(session, tradeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(session) { it.copy(message = "读取失败，返回后再试") }
            }
        }
    }

    private suspend fun load(session: Int, tradeId: Long?) {
        val choices = choices()
        if (tradeId == null) {
            val last = invest.lastPortfolioId()
            val id = (choices.firstOrNull { it.id == last } ?: choices.firstOrNull())?.id
            update(session) { it.copy(loaded = true, portfolios = choices, portfolioId = id) }
            return
        }
        val trade = invest.trade(tradeId)
        val portfolio = choices.firstOrNull { p -> p.securities.any { it.id == trade?.securityId } }
        if (trade == null || portfolio == null) {
            update(session) { it.copy(message = "这笔交易已经不在了") }
        } else {
            update(session) { it.filled(trade, portfolio, choices) }
        }
        refreshWarning()
    }

    private fun TradeEntryUi.filled(t: InvestTradeEntity, p: PortfolioChoice, choices: List<PortfolioChoice>): TradeEntryUi {
        val dividend = t.type == TradeType.DIVIDEND
        val opening = t.type == TradeType.OPENING
        val cashDividend = t.type == TradeType.CASH_DIVIDEND
        val next = copy(
            loaded = true,
            portfolios = choices,
            portfolioId = p.id,
            editCurrency = p.currency,
            securityId = t.securityId,
            type = t.type,
            quantity = if (cashDividend) "" else QuantityParser.formatPlain(t.qtyE8),
            price = if (dividend || opening || cashDividend) "" else PriceParser.formatPlain(t.priceE8),
            cost = if (opening) FeeParser.formatPlain(t.gross) else "",
            amount = if (cashDividend) FeeParser.formatPlain(t.gross) else "",
            fee = if (dividend || t.fee == 0L) "" else FeeParser.formatPlain(t.fee),
            note = t.note,
            openingByUnitPrice = !opening, // 改已有的期初：从存下的总额开始，不动成本
        ).at(t.occurredAt)
        return next.copy(field = next.fields.first())
    }

    private suspend fun choices(): List<PortfolioChoice> = invest.snapshot().portfolios.map { p ->
        PortfolioChoice(
            p.portfolio.id,
            p.portfolio.name,
            p.portfolio.currency,
            p.securities.map { SecurityChoice(it.security.id, it.security.name, it.security.code.orEmpty(), it.trades) },
        )
    }

    private fun TradeEntryUi.at(millis: Long): TradeEntryUi =
        copy(occurredAt = millis, timeText = InvestFormat.dateTime(millis, zone, clock()), timeError = null)

    private inline fun update(session: Int, change: (TradeEntryUi) -> TradeEntryUi) =
        _state.update { if (it.session == session) change(it) else it }

    fun pickPortfolio(id: Long) = _state.update {
        if (it.portfolioId == id) it else it.copy(portfolioId = id, securityId = null, message = null)
    }

    fun pickSecurity(id: Long) {
        _state.update { it.copy(securityId = id, field = it.fields.first(), message = null, fieldErrors = emptyMap()) }
        refreshWarning()
    }

    /**
     * 换类型。换成分红时清掉成交价和手续费（L1），看不见的旧内容不能挡住保存。
     * 标的、时间、数量、成交价、成本、到账金额都留着（换回来不用重填）；正在填的那一项被换没了就回到第一项。
     */
    fun pickType(type: TradeType) {
        _state.update {
            val next = if (type == TradeType.DIVIDEND) it.copy(type = type, price = "", fee = "") else it.copy(type = type)
            val field = if (it.field in next.fields) it.field else next.fields.first()
            // 上一个类型的软提醒带着它的叫法，换类型时先去掉，查完再显示
            val warning = if (type == it.type) it.laterOpeningWarning else null
            next.copy(field = field, message = null, fieldErrors = emptyMap(), timeError = null, laterOpeningWarning = warning)
        }
        refreshWarning()
    }

    private var warningJob: Job? = null

    /** 补录早于期初的软提醒：看这个标的有没有比选的时间更晚的期初。查不出来就当没有。 */
    private fun refreshWarning() {
        warningJob?.cancel()
        val st = _state.value
        val securityId = st.securityId
        if (st.type == TradeType.OPENING || securityId == null || !st.loaded) {
            _state.update { it.copy(laterOpeningWarning = null) }
            return
        }
        warningJob = viewModelScope.launch {
            val later = try {
                invest.hasLaterOpening(securityId, st.occurredAt, st.editingId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            update(st.session) { cur ->
                if (cur.securityId == securityId && cur.occurredAt == st.occurredAt && cur.type == st.type) {
                    cur.copy(laterOpeningWarning = if (later) warningText(cur) else null)
                } else {
                    cur
                }
            }
        }
    }

    private fun warningText(st: TradeEntryUi): String {
        val s = st.security
        val openingAt = s?.trades?.filter { it.type == TradeType.OPENING && it.occurredAt > st.occurredAt && it.id != st.editingId }
            ?.minOfOrNull { it.occurredAt }
        val when_ = openingAt?.let { "（${InvestFormat.day(it, zone, clock())}）" }.orEmpty()
        val verb = when (st.type) {
            TradeType.BUY -> "买入"
            TradeType.SELL -> "卖出"
            TradeType.CASH_DIVIDEND -> "现金分红"
            else -> "分红"
        }
        return "你在“期初”${when_}之前补录了一笔${s?.name.orEmpty()} ${verb}：期初已经包含了那之前的全部历史，再补录会重复算。要继续保存吗？"
    }

    /** 换日期，钟点不变。 */
    fun setDate(date: LocalDate) {
        _state.update {
            val time = Instant.ofEpochMilli(it.occurredAt).atZone(zone).toLocalTime()
            it.at(date.atTime(time).atZone(zone).toInstant().toEpochMilli()).copy(message = null)
        }
        refreshWarning()
    }

    /** 换钟点，日期不变。 */
    fun setTime(hour: Int, minute: Int) {
        _state.update {
            val date = Instant.ofEpochMilli(it.occurredAt).atZone(zone).toLocalDate()
            it.at(date.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()).copy(message = null)
        }
        refreshWarning()
    }

    /** 现在选的时间在账本时区里的日期、钟点（选择器的初始值）。 */
    fun localDate(): LocalDate = Instant.ofEpochMilli(_state.value.occurredAt).atZone(zone).toLocalDate()

    fun localTime(): LocalTime = Instant.ofEpochMilli(_state.value.occurredAt).atZone(zone).toLocalTime()

    /** 期初页切换“按单价 / 按总额填”：填过的数字都留着，正在填的那一项没了就回到数量。 */
    fun pickOpeningMode(byUnitPrice: Boolean) = _state.update {
        if (it.openingByUnitPrice == byUnitPrice) {
            it
        } else {
            val next = it.copy(openingByUnitPrice = byUnitPrice)
            val field = if (it.field in next.fields) it.field else TradeField.QUANTITY
            next.copy(field = field, message = null, fieldErrors = emptyMap())
        }
    }

    fun setNote(note: String) = _state.update { it.copy(note = note) }

    fun focus(field: TradeField) = _state.update { it.copy(field = field) }

    /** 键盘的“下一项”：数量 → 成交价 → 手续费 → 数量（期初是 数量 → 成本 → 手续费；分红只有数量）。 */
    fun next() = _state.update {
        val fields = it.fields
        it.copy(field = fields[(fields.indexOf(it.field) + 1) % fields.size])
    }

    /** 键盘上的数字键、“.”、“00”和退格（“⌫”）。格式对不对保存时由仓库检查。 */
    fun key(label: String) = _state.update { st ->
        val new = typed(st.value(st.field), label)
        when (st.field) {
            TradeField.QUANTITY -> st.copy(quantity = new, message = null, fieldErrors = emptyMap())
            TradeField.PRICE -> st.copy(price = new, message = null, fieldErrors = emptyMap())
            TradeField.FEE -> st.copy(fee = new, message = null, fieldErrors = emptyMap())
            TradeField.COST -> st.copy(cost = new, message = null, fieldErrors = emptyMap())
            TradeField.AMOUNT -> st.copy(amount = new, message = null, fieldErrors = emptyMap())
        }
    }

    fun save(onSaved: () -> Unit) {
        val st = _state.value
        if (!st.canSave) return
        _state.value = st.copy(saving = true, message = null, timeError = null, fieldErrors = emptyMap())
        viewModelScope.launch {
            val result = try {
                if (st.editingId == null) invest.saveTrade(st.draft()) else invest.updateTrade(st.editingId, st.draft())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有保存：内容可能已经在别处改过或删掉了，返回后再试") }
                return@launch
            }
            when (result) {
                is TradeResult.Saved -> {
                    if (st.editingId == null) remember(st.portfolioId)
                    onSaved()
                }
                is TradeResult.Invalid -> update(st.session) { it.withErrors(result.errors) }
                is TradeResult.Refused -> refused(st, result.reason)
                is TradeResult.Deleted -> error("saving never deletes")
            }
        }
    }

    /** 保存被拒：时间的错放在时间上，数量、成本、手续费、成交价的错放在各自那一行，其余合起来显示；同时放开保存键（WI-8-10）。 */
    private fun TradeEntryUi.withErrors(errors: Map<TradeDraftField, TradeDraftProblem>): TradeEntryUi {
        val perField = linkedMapOf<TradeField, String>()
        val other = mutableListOf<String>()
        var time: String? = null
        for ((f, p) in errors) {
            when (f) {
                TradeDraftField.TIME -> time = p.message
                TradeDraftField.QUANTITY -> perField[TradeField.QUANTITY] = p.message
                TradeDraftField.PRICE -> perField[TradeField.PRICE] = p.message
                TradeDraftField.FEE -> perField[TradeField.FEE] = p.message
                TradeDraftField.GROSS -> when (type) {
                    TradeType.OPENING -> perField[TradeField.COST] = p.message
                    TradeType.CASH_DIVIDEND -> perField[TradeField.AMOUNT] = p.message
                    else -> other += p.message
                }
                TradeDraftField.SECURITY -> other += p.message
            }
        }
        // 仓库的时间检查要等其他项都对了才做；这里先查，让用户一次看到所有错
        if (time == null && occurredAt > clock()) time = "时间不能晚于现在"
        return copy(saving = false, timeError = time, fieldErrors = perField, message = other.joinToString("\n").ifEmpty { null })
    }

    /** 记下这次用的组合，下次默认选它。交易已经存好了，这一步不成也不报错。 */
    private suspend fun remember(portfolioId: Long?) {
        try {
            portfolioId?.let { invest.rememberPortfolio(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 只是默认值
        }
    }

    fun requestDelete() = _state.update {
        if (it.editingId != null && it.canSave) it.copy(confirmDelete = true, message = null) else it
    }

    fun cancelDelete() = _state.update { it.copy(confirmDelete = false) }

    fun confirmDelete(onDeleted: () -> Unit) {
        val st = _state.value
        val id = st.editingId ?: return
        if (!st.canSave) return
        _state.value = st.copy(saving = true, confirmDelete = false, message = null, timeError = null)
        viewModelScope.launch {
            val result = try {
                invest.deleteTrade(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有删除：这笔交易可能已经不在了，返回后再试") }
                return@launch
            }
            if (result is TradeResult.Refused) refused(st, result.reason) else onDeleted()
        }
    }

    private fun refused(st: TradeEntryUi, reason: TradeEditResult) = update(st.session) {
        val now = it.copy(saving = false)
        when (reason) {
            TradeEditResult.FutureTime -> now.copy(timeError = "时间不能晚于现在")
            is TradeEditResult.CurrencyMismatch -> now.copy(message = "只能改到同币种组合里的标的")
            is TradeEditResult.Oversell -> now.copy(message = oversell(st, reason.error, reason.occurredAt))
            TradeEditResult.Ok -> error("Ok is not a refusal")
        }
    }

    private fun oversell(st: TradeEntryUi, error: SellExceedsHolding, occurredAt: Long): String {
        // 卖超的是正在填的这笔，就用它的标的；否则是库里别的那笔
        val security = if (error.tradeId == (st.editingId ?: TradePreview.NEW_ID)) {
            st.security
        } else {
            st.portfolios.flatMap { it.securities }.firstOrNull { s -> s.trades.any { it.id == error.tradeId } } ?: st.security
        }
        val day = InvestFormat.day(occurredAt, zone, clock())
        val unit = security?.unit.orEmpty()
        return "卖不了：${day}这时只持有 ${InvestFormat.quantity(error.availableE8)} $unit，" +
            "想卖 ${InvestFormat.quantity(error.wantedE8)}。补录以前的卖出、或者删改买入，也会这样检查，没通过就不保存。"
    }

    // ---------- 新标的 ----------

    fun startNewSecurity() = _state.update { it.copy(newSecurity = NewSecurityUi(), message = null) }

    fun cancelNewSecurity() = _state.update { it.copy(newSecurity = null) }

    fun editNewName(name: String) = _state.update { it.copy(newSecurity = it.newSecurity?.copy(name = name, message = null)) }

    fun editNewCode(code: String) = _state.update { it.copy(newSecurity = it.newSecurity?.copy(code = code, message = null)) }

    /** 建在当前组合里，建好就选中它。 */
    fun addSecurity() {
        val st = _state.value
        val form = st.newSecurity ?: return
        val portfolioId = st.portfolioId ?: return
        if (form.saving) return
        _state.value = st.copy(newSecurity = form.copy(saving = true, message = null))
        fun failed(message: String) =
            update(st.session) { it.copy(newSecurity = it.newSecurity?.copy(saving = false, message = message)) }
        viewModelScope.launch {
            try {
                val result = invest.createSecurity(portfolioId, form.name, form.code)
                if (result is SecurityResult.Ok) {
                    val choices = choices()
                    update(st.session) {
                        it.copy(portfolios = choices, securityId = result.id, field = it.fields.first(), newSecurity = null)
                    }
                    refreshWarning()
                } else {
                    failed(securityMessage(result))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed("没有添加：组合可能已经在别处删掉了，返回后再试")
            }
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}

/** 自带键盘按一下之后输入框里的文字（数字、“.”、“00”、退格“⌫”）。格式对不对保存时再查。 */
internal fun typed(old: String, label: String): String = when (label) {
    "⌫" -> old.dropLast(1)
    "." -> if ('.' in old) old else (old.ifEmpty { "0" } + ".")
    "00" -> if (old.isEmpty()) old else old + "00"
    else -> old + label
}

/** 标的名称、代码不合格时的提示（记一笔页的新标的和改标的页共用）。 */
internal fun securityMessage(result: SecurityResult): String = when (result) {
    SecurityResult.NameBlank -> "请填名称"
    SecurityResult.NameTooLong -> "名称最多 20 字"
    SecurityResult.NameDuplicate -> "名称已存在"
    SecurityResult.CodeTooLong -> "代码最多 16 字"
    SecurityResult.CodeDuplicate -> "代码已存在"
    is SecurityResult.Ok -> error("not a refusal")
}
