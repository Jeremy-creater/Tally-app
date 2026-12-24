package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.ChartScale
import app.tally.core.invest.CurrentPrice
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.PriceChartScale
import app.tally.core.invest.PriceParser
import app.tally.core.invest.PricePoint
import app.tally.core.invest.SecurityMoveResult
import app.tally.core.invest.Tone
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeAmountsResult
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import app.tally.core.money.MoneyResult
import app.tally.data.invest.InvestMarketEntity
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.InvestSnapshot
import app.tally.data.invest.PriceResult
import app.tally.data.invest.SecurityCounts
import app.tally.data.invest.SecurityEditResult
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 标的页交易记录里的一行。[amount]：买入花的钱；卖出的“已实现 …”（按盈亏上色）；份额分红“不花钱”；现金分红“+到账金额”。 */
data class SecurityTradeUi(
    val tradeId: Long,
    val type: TradeType,
    val title: String,
    val detail: String,
    val time: String,
    val amount: SignedText,
)

/** 走势图：坐标是 core 算好的整数；[costLabel] 在成本线旁，[from]、[to] 是横轴两头。 */
data class PriceChartUi(val scale: ChartScale, val costLabel: String?, val from: String, val to: String)

/** 改标的页里可选的组合。 */
data class MoveTargetUi(val id: Long, val name: String, val currency: InvestCurrency)

/** “填现价”对话框里正在填的内容。 */
data class PriceDialogUi(val text: String = "", val error: String? = null, val saving: Boolean = false)

/** 改标的页。[deleteCounts] 不为 null 时在问要不要删。 */
data class SecurityEditorUi(
    val name: String,
    val code: String,
    val marketId: Long?,
    val portfolioId: Long,
    val message: String? = null,
    val saving: Boolean = false,
    val deleteCounts: SecurityCounts? = null,
)

/** 单个标的页要显示的东西。[loaded] 为假时还没读完；[failed] 读取出错；[gone] 标的已经不在了。 */
data class InvestSecurityUi(
    val securityId: Long? = null,
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val gone: Boolean = false,
    val name: String = "",
    val code: String = "",
    val marketId: Long? = null,
    val portfolioId: Long? = null,
    val portfolioName: String = "",
    val currency: InvestCurrency = InvestCurrency.CNY,
    val marketValue: String = "",
    val netInvested: String = "",
    val quantity: String = "",
    val cost: String = "",
    val price: String = "",
    val fromTrade: Boolean = false,
    val lastEntered: String? = null,
    val pl: SignedText = SignedText("", Tone.FLAT),
    val returnRate: SignedText = SignedText("", Tone.FLAT),
    val realized: SignedText = SignedText("", Tone.FLAT),
    val chart: PriceChartUi? = null,
    val trades: List<SecurityTradeUi> = emptyList(),
    val portfolios: List<MoveTargetUi> = emptyList(),
    val markets: List<InvestMarketEntity> = emptyList(),
    val priceDialog: PriceDialogUi? = null,
    val editor: SecurityEditorUi? = null,
)

/**
 * 单个标的页（PRD F12-6/F12-8/F12-11，效果图 ⑨ ⑭ ⑮）：自己按标的 id 读快照（进程重建后照样读得出），
 * 填现价、改名称代码市场所属组合、删标的。时间用账本的时钟 [clock]。
 * 保存进行中再点不会再写一次（L3），被拒绝后可以改了再存（L12）。
 * 仓库抛异常（比如标的在别处删掉了）只显示提示，不崩。
 */
class InvestSecurityViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(InvestSecurityUi())
    val state: StateFlow<InvestSecurityUi> = _state.asStateFlow()

    private var reading: Job? = null

    /** 重读标的 [securityId]（进页面、改删交易回来、写完时）；同一个标的先留着旧内容和打开着的框。 */
    fun refresh(securityId: Long) {
        if (_state.value.securityId != securityId) _state.value = InvestSecurityUi(securityId = securityId)
        reading?.cancel()
        reading = viewModelScope.launch {
            val read = try {
                val snapshot = invest.snapshot()
                toUi(snapshot, invest.markets().first(), securityId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                InvestSecurityUi(securityId = securityId, loaded = true, failed = true)
            }
            _state.update { read.copy(priceDialog = it.priceDialog, editor = it.editor) }
        }
    }

    private fun toUi(snapshot: InvestSnapshot, markets: List<InvestMarketEntity>, securityId: Long): InvestSecurityUi {
        val portfolio = snapshot.portfolios.firstOrNull { p -> p.securities.any { it.security.id == securityId } }
            ?: return InvestSecurityUi(securityId = securityId, loaded = true, gone = true)
        val s = snapshot.security(securityId)
        val m = s.metrics
        val now = clock()
        val currency = portfolio.portfolio.currency
        val code = s.security.code.orEmpty()
        val etf = InvestFormat.isEtf(s.security.name, code)
        fun priceText(e6: Long?) = e6?.let { InvestFormat.price(it, etf) } ?: NONE
        fun signed(minor: Long?) =
            SignedText(minor?.let(InvestFormat::signedPlain) ?: NONE, InvestFormat.tone(minor ?: 0))

        val price = when (val current = m.price) {
            is CurrentPrice.Entered -> current.priceE8
            is CurrentPrice.TradeFallback -> current.priceE8
            CurrentPrice.None -> null
        }
        // 数量后面的单位：代码；纯数字的代码说“份”；没填代码不写
        val unit = if (code.isNotEmpty() && code.all { it in '0'..'9' }) "份" else code
        val realizedBySell = m.position.sells.associate { it.tradeId to it.realizedMinor }
        val trades = s.trades
            .sortedWith(compareByDescending<Trade> { it.occurredAt }.thenByDescending { it.id })
            .map { t ->
                val dividend = t.type == TradeType.DIVIDEND
                val opening = t.type == TradeType.OPENING
                val quantity = InvestFormat.quantity(t.qtyE8)
                val suffix = if (unit.isEmpty()) "" else " $unit"
                val fee = if (dividend || t.feeMinor == 0L) "" else " · 手续费 ${InvestFormat.plainNoSymbol(t.feeMinor)}"
                SecurityTradeUi(
                    tradeId = t.id,
                    type = t.type,
                    title = when (t.type) {
                        TradeType.BUY -> "买入"
                        TradeType.SELL -> "卖出"
                        TradeType.DIVIDEND -> "分红"
                        TradeType.OPENING -> "期初"
                        TradeType.CASH_DIVIDEND -> "现金分红"
                    },
                    detail = when {
                        t.type == TradeType.CASH_DIVIDEND -> ""
                        dividend -> "+$quantity${suffix.ifEmpty { " 份" }}"
                        opening -> "$quantity${suffix.ifEmpty { " 份" }}${openingFee(t)}"
                        else -> "$quantity$suffix × ${InvestFormat.price(t.priceE8, etf)}$fee"
                    },
                    time = InvestFormat.day(t.occurredAt, zone, now),
                    amount = when (t.type) {
                        TradeType.BUY, TradeType.OPENING -> { // 期初的成本 = 存的成本总额 + 手续费（TradeMath 已按此算）
                            val amounts = TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor, t.gross) as TradeAmountsResult.Ok
                            SignedText(InvestFormat.plain(amounts.amounts.cost, currency), Tone.UP)
                        }
                        TradeType.SELL -> {
                            val realized = realizedBySell.getValue(t.id)
                            SignedText("已实现 ${InvestFormat.signedPlain(realized)}", InvestFormat.tone(realized))
                        }
                        TradeType.DIVIDEND -> SignedText("不花钱", Tone.FLAT)
                        TradeType.CASH_DIVIDEND -> SignedText("+" + InvestFormat.plain(t.gross, currency), Tone.UP)
                    },
                )
            }

        val points = s.prices.map { PricePoint(it.enteredAt, it.priceE8) }
        val chart = PriceChartScale.of(points, m.dilutedCostE8)?.let { scale ->
            val first = points.minOf { it.at }
            val last = points.maxOf { it.at }
            PriceChartUi(
                scale = scale,
                costLabel = m.dilutedCostE8?.let { "成本 ${InvestFormat.price(it, etf)}" },
                from = axisLabel(first, first, last),
                to = axisLabel(last, first, last),
            )
        }

        return InvestSecurityUi(
            securityId = securityId,
            loaded = true,
            name = s.security.name,
            code = code,
            marketId = s.security.marketId,
            portfolioId = portfolio.portfolio.id,
            portfolioName = portfolio.portfolio.name,
            currency = currency,
            marketValue = m.marketValueMinor?.let(InvestFormat::plainNoSymbol) ?: NONE,
            netInvested = InvestFormat.plainNoSymbol(m.position.netInvestedMinor),
            quantity = InvestFormat.quantity(m.position.qtyE8),
            cost = priceText(m.dilutedCostE8),
            price = priceText(price),
            fromTrade = m.price is CurrentPrice.TradeFallback,
            lastEntered = (m.price as? CurrentPrice.Entered)?.let {
                "上次 ${InvestFormat.price(it.priceE8, etf)} · ${InvestFormat.dateTime(it.enteredAt, zone, now)} 填的"
            },
            pl = signed(m.plMinor),
            returnRate = SignedText(InvestFormat.percent(m.returnBp), InvestFormat.tone(m.returnBp ?: 0)),
            realized = signed(m.position.realizedTotalMinor),
            chart = chart,
            trades = trades,
            portfolios = snapshot.portfolios.map { MoveTargetUi(it.portfolio.id, it.portfolio.name, it.portfolio.currency) },
            markets = markets,
        )
    }

    /** 横轴两头：跨年写“2025年9月”，跨月写“9月”，同一个月里写“12月8日”。 */
    private fun axisLabel(at: Long, first: Long, last: Long): String {
        fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val d = date(at)
        val a = date(first)
        val b = date(last)
        return when {
            a.year != b.year -> "${d.year}年${d.monthValue}月"
            a.monthValue != b.monthValue -> "${d.monthValue}月"
            else -> "${d.monthValue}月${d.dayOfMonth}日"
        }
    }

    // ---------- 填现价 ----------

    fun openPrice() = _state.update { if (it.loaded && !it.failed && !it.gone) it.copy(priceDialog = PriceDialogUi()) else it }

    fun closePrice() = _state.update { it.copy(priceDialog = null) }

    fun priceKey(label: String) = _state.update { st ->
        st.copy(priceDialog = st.priceDialog?.let { it.copy(text = typed(it.text, label), error = null) })
    }

    fun savePrice() {
        val st = _state.value
        val dialog = st.priceDialog ?: return
        val id = st.securityId ?: return
        if (dialog.saving) return
        val priceE8 = when (val parsed = PriceParser.parse(dialog.text)) {
            is MoneyResult.Ok -> parsed.value
            is MoneyResult.Err -> {
                updateDialog(id) { it.copy(error = TradeDraftValidator.priceMessage(parsed.error)) }
                return
            }
        }
        updateDialog(id) { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = try {
                invest.enterPrice(id, priceE8)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (result is PriceResult.Ok) {
                update(id) { it.copy(priceDialog = null) }
                if (_state.value.securityId == id) refresh(id)
            } else {
                updateDialog(id) { it.copy(saving = false, error = NOT_SAVED) }
            }
        }
    }

    private inline fun update(securityId: Long, change: (InvestSecurityUi) -> InvestSecurityUi) =
        _state.update { if (it.securityId == securityId) change(it) else it }

    private inline fun updateDialog(securityId: Long, change: (PriceDialogUi) -> PriceDialogUi) =
        update(securityId) { it.copy(priceDialog = it.priceDialog?.let(change)) }

    // ---------- 改标的 ----------

    fun openEditor() = _state.update {
        val portfolioId = it.portfolioId
        if (portfolioId == null) it else it.copy(editor = SecurityEditorUi(it.name, it.code, it.marketId, portfolioId))
    }

    fun closeEditor() = _state.update { it.copy(editor = null) }

    private inline fun edit(change: (SecurityEditorUi) -> SecurityEditorUi) =
        _state.update { it.copy(editor = it.editor?.let(change)) }

    private inline fun edit(securityId: Long, change: (SecurityEditorUi) -> SecurityEditorUi) =
        update(securityId) { it.copy(editor = it.editor?.let(change)) }

    fun editName(name: String) = edit { it.copy(name = name, message = null) }

    fun editCode(code: String) = edit { it.copy(code = code, message = null) }

    fun editMarket(marketId: Long?) = edit { it.copy(marketId = marketId, message = null) }

    fun editPortfolio(portfolioId: Long) = edit { it.copy(portfolioId = portfolioId, message = null) }

    fun saveEditor() {
        val st = _state.value
        val e = st.editor ?: return
        val id = st.securityId ?: return
        if (e.saving) return
        edit(id) { it.copy(saving = true, message = null) }
        viewModelScope.launch {
            val result = try {
                invest.editSecurity(id, e.name, e.code, e.marketId, e.portfolioId)
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                edit(id) { it.copy(saving = false, message = NOT_SAVED) }
                return@launch
            }
            if (result == SecurityEditResult.Ok) {
                update(id) { it.copy(editor = null) }
                if (_state.value.securityId == id) refresh(id)
            } else {
                update(id) { ui -> ui.copy(editor = ui.editor?.copy(saving = false, message = refusal(ui, e, result))) }
            }
        }
    }

    private fun refusal(ui: InvestSecurityUi, e: SecurityEditorUi, result: SecurityEditResult): String = when (result) {
        SecurityEditResult.Ok -> error("Ok is not a refusal")
        is SecurityEditResult.Refused -> securityMessage(result.reason)
        is SecurityEditResult.Blocked -> {
            val target = "“${ui.portfolios.firstOrNull { it.id == e.portfolioId }?.name.orEmpty()}”"
            when (val move = result.reason) {
                is SecurityMoveResult.CurrencyMismatch -> {
                    val to = spaced(move.to.nameZh)
                    val from = spaced(move.from.nameZh)
                    "${target}是${to}组合，${ui.name}已经有${from}的交易，不能移过去。只能移到同币种的组合。"
                }
                SecurityMoveResult.NameClash -> "${target}里已经有同名标的，不能移过去。"
                SecurityMoveResult.CodeClash -> "${target}里已经有同代码的标的，不能移过去。"
                SecurityMoveResult.Ok -> error("Ok is not a refusal")
            }
        }
    }

    /** 中文夹着英文币种代码时两边空一格（“有 USDT 的”），中文币种名不空（“是美元组合”）。 */
    private fun spaced(word: String): String = if (word.all { it.code < 128 }) " $word " else word

    fun requestDelete() {
        val st = _state.value
        val id = st.securityId ?: return
        if (st.editor?.saving != false) return
        viewModelScope.launch {
            try {
                val counts = invest.deleteCounts(id)
                edit(id) { it.copy(deleteCounts = counts, message = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                edit(id) { it.copy(message = NOT_DELETED) }
            }
        }
    }

    fun cancelDelete() = edit { it.copy(deleteCounts = null) }

    fun confirmDelete(onDeleted: () -> Unit) {
        val st = _state.value
        val id = st.securityId ?: return
        if (st.editor?.saving != false) return
        edit(id) { it.copy(saving = true, deleteCounts = null, message = null) }
        viewModelScope.launch {
            try {
                invest.deleteSecurity(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                edit(id) { it.copy(saving = false, message = NOT_DELETED) }
                return@launch
            }
            update(id) { it.copy(editor = null) }
            onDeleted()
        }
    }

    private companion object {
        const val NONE = "—"
        const val NOT_SAVED = "没有保存：这个标的可能已经在别处改过或删掉了，返回后再试"
        const val NOT_DELETED = "没有删除：这个标的可能已经不在了，返回后再试"
    }
}
