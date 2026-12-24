package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CurrentPrice
import app.tally.core.invest.HoldingSortKey
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.OverviewBuilder
import app.tally.core.invest.Tone
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeAmountsResult
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.InvestSecurityEntity
import app.tally.data.invest.InvestSnapshot
import app.tally.data.invest.PortfolioSnapshot
import java.math.BigInteger
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * “持仓”表里的一个标的（PRD F15）：每格的文字，加四个排序用的数（没有价格的是 null，排序时永远在最后）。
 * [share] 是占本组合市值的百分比；[priceTone] 是现价和成本比：高红、低绿、相等不上色。
 */
data class HoldingUi(
    val securityId: Long,
    val name: String,
    val code: String,
    val fromTrade: Boolean,
    val marketValue: String,
    val pl: SignedText,
    val returnRate: SignedText,
    val quantity: String,
    val share: String,
    val costPrice: String,
    val price: String,
    val priceTone: Tone,
    val marketValueMinor: Long?,
    val returnBp: Long?,
    val qtyE8: Long,
    val costE8: Long?,
) {
    /** 表头排序用的值。 */
    fun sortValue(key: HoldingSortKey): Long? = when (key) {
        HoldingSortKey.MARKET_VALUE -> marketValueMinor
        HoldingSortKey.RETURN_RATE -> returnBp
        HoldingSortKey.QUANTITY -> qtyE8
        HoldingSortKey.COST_PRICE -> costE8
    }
}

/** “交易记录”里的一笔：[amount] 是买入花的钱、卖出拿回的钱；份额分红写“不花钱”，现金分红是带加号的到账金额。 */
data class TradeRowUi(
    val tradeId: Long,
    val type: TradeType,
    val title: String,
    val detail: String,
    val time: String,
    val amount: String,
)

/**
 * 一笔交易在列表里的样子（组合的“交易记录”和流水页共用，F19）。[title] 是名称；[detail] 是数量（买卖带成交价）加上
 * [tail]（调用方给，普通交易用）；[time] 单独放右边。期初持仓：[detail] 是“数量 份”（有手续费时加“含手续费”），
 * 金额 = 成本 + 手续费，读存下来的成本总额，绝不用 数量 × 显示价（会差几分）。
 */
internal fun tradeRow(security: InvestSecurityEntity, t: Trade, currency: InvestCurrency, time: String, tail: String): TradeRowUi {
    val amounts = (TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor, t.gross) as TradeAmountsResult.Ok).amounts
    val quantity = InvestFormat.quantity(t.qtyE8)
    return TradeRowUi(
        tradeId = t.id,
        type = t.type,
        title = security.name,
        detail = when (t.type) {
            TradeType.OPENING -> "$quantity 份${openingFee(t)}"
            TradeType.DIVIDEND -> "+$quantity 份$tail"
            TradeType.CASH_DIVIDEND -> "现金分红$tail"
            TradeType.BUY, TradeType.SELL -> {
                val etf = InvestFormat.isEtf(security.name, security.code.orEmpty())
                "$quantity × ${InvestFormat.price(t.priceE8, etf)}$tail"
            }
        },
        time = time,
        amount = when (t.type) {
            TradeType.BUY, TradeType.OPENING -> InvestFormat.plain(amounts.cost, currency)
            TradeType.SELL -> InvestFormat.plain(amounts.proceeds, currency)
            TradeType.DIVIDEND -> "不花钱"
            TradeType.CASH_DIVIDEND -> "+" + InvestFormat.plain(amounts.gross, currency)
        },
    )
}

internal fun openingFee(t: Trade): String = if (t.feeMinor == 0L) "" else " · 含手续费 ${InvestFormat.plainNoSymbol(t.feeMinor)}"

/** “已清仓”里的一个标的。 */
data class ClosedUi(val securityId: Long, val name: String, val code: String, val lastSell: String, val realized: SignedText)

/** “还没有交易”里的一个标的。 */
data class NoTradeUi(val securityId: Long, val name: String, val code: String)

/** 组合详情页要显示的东西。[loaded] 为假时还没读完；[failed] 读取出错；[gone] 组合已经不在了。 */
data class InvestPortfolioUi(
    val portfolioId: Long? = null,
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val gone: Boolean = false,
    val name: String = "",
    val currency: InvestCurrency = InvestCurrency.CNY,
    val marketValue: String = "",
    val pl: SignedText = SignedText("", Tone.FLAT),
    val returnRate: SignedText = SignedText("", Tone.FLAT),
    val netInvested: String = "",
    val realized: SignedText = SignedText("", Tone.FLAT),
    val share: String = "",
    val target: String = "",
    val holdings: List<HoldingUi> = emptyList(),
    val trades: List<TradeRowUi> = emptyList(),
    val closed: List<ClosedUi> = emptyList(),
    val noTrade: List<NoTradeUi> = emptyList(),
)

/**
 * 组合详情页（PRD F12-8，效果图 ⑤ ⑪）：读快照，汇总用 core 的 PortfolioSummary，占总资产用总览同一套算法，
 * 这里只换成文字。时间用账本的时钟 [clock]。读取出错时给提示，不让 App 退出。
 */
class InvestPortfolioViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(InvestPortfolioUi())
    val state: StateFlow<InvestPortfolioUi> = _state.asStateFlow()

    private var reading: Job? = null

    /** 重读组合 [portfolioId]（进页面、改删交易回来时）；同一个组合先留着旧内容，换组合先清空。 */
    fun refresh(portfolioId: Long) {
        if (_state.value.portfolioId != portfolioId) _state.value = InvestPortfolioUi(portfolioId = portfolioId)
        reading?.cancel()
        reading = viewModelScope.launch {
            _state.value = try {
                val snapshot = invest.snapshot()
                val portfolio = snapshot.portfolios.firstOrNull { it.portfolio.id == portfolioId }
                if (portfolio == null) {
                    InvestPortfolioUi(portfolioId = portfolioId, loaded = true, gone = true)
                } else {
                    toUi(snapshot, portfolio, clock())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                InvestPortfolioUi(portfolioId = portfolioId, loaded = true, failed = true)
            }
        }
    }

    private fun toUi(snapshot: InvestSnapshot, p: PortfolioSnapshot, now: Long): InvestPortfolioUi {
        val summary = p.overviewPortfolio().summary
        val share = OverviewBuilder.build(snapshot.overviewPortfolios(), snapshot.rates, now, zone, snapshot.cashBook())
            .assetShareMille(p.portfolio.id)
        val securities = p.securities.associateBy { it.security.id }
        fun name(id: Long) = securities.getValue(id).security.name
        fun code(id: Long) = securities.getValue(id).security.code.orEmpty()

        val holdings = summary.holdings.map { row ->
            val m = row.metrics
            val etf = InvestFormat.isEtf(name(row.securityId), code(row.securityId))
            val price = when (val current = m.price) {
                is CurrentPrice.Entered -> current.priceE8
                is CurrentPrice.TradeFallback -> current.priceE8
                else -> null
            }
            val mv = m.marketValueMinor
            val cost = m.dilutedCostE8
            HoldingUi(
                securityId = row.securityId,
                name = name(row.securityId),
                code = code(row.securityId),
                fromTrade = m.price is CurrentPrice.TradeFallback,
                marketValue = mv?.let(InvestFormat::plainNoSymbol) ?: NONE,
                pl = m.plMinor?.let { SignedText(InvestFormat.signedPlain(it), InvestFormat.tone(it)) } ?: SignedText(NONE, Tone.FLAT),
                returnRate = SignedText(InvestFormat.percent(m.returnBp), InvestFormat.tone(m.returnBp ?: 0)),
                quantity = InvestFormat.quantityCompact(m.position.qtyE8),
                share = InvestFormat.shareText(shareMille(mv, summary.marketValueMinor)),
                costPrice = priceText(cost, etf),
                price = priceText(price, etf),
                priceTone = if (price != null && cost != null) InvestFormat.tone(price.compareTo(cost).toLong()) else Tone.FLAT,
                marketValueMinor = mv,
                returnBp = m.returnBp,
                qtyE8 = m.position.qtyE8,
                costE8 = cost,
            )
        }

        // 新的在上；同一时间后记的在上
        val trades = p.securities
            .flatMap { s -> s.trades.map { s to it } }
            .sortedWith(compareByDescending<Pair<*, Trade>> { it.second.occurredAt }.thenByDescending { it.second.id })
            .map { (s, t) ->
                val time = InvestFormat.dateTime(t.occurredAt, zone, now)
                val fee = if (t.type == TradeType.DIVIDEND || t.feeMinor == 0L) "" else " · 手续费 ${InvestFormat.plainNoSymbol(t.feeMinor)}"
                tradeRow(s.security, t, p.portfolio.currency, time, fee)
            }

        return InvestPortfolioUi(
            portfolioId = p.portfolio.id,
            loaded = true,
            name = p.portfolio.name,
            currency = p.portfolio.currency,
            marketValue = InvestFormat.plainNoSymbol(summary.marketValueMinor),
            pl = SignedText(InvestFormat.signedPlain(summary.plMinor), InvestFormat.tone(summary.plMinor)),
            returnRate = SignedText(InvestFormat.percent(summary.returnBp), InvestFormat.tone(summary.returnBp ?: 0)),
            netInvested = InvestFormat.plainNoSymbol(summary.netInvestedMinor),
            realized = SignedText(InvestFormat.signedPlain(summary.realizedAllMinor), InvestFormat.tone(summary.realizedAllMinor)),
            share = InvestFormat.shareText(share),
            target = p.portfolio.targetBp?.let { "${it / 100}%" } ?: NONE,
            holdings = holdings,
            trades = trades,
            closed = summary.closed.map {
                ClosedUi(
                    securityId = it.securityId,
                    name = name(it.securityId),
                    code = code(it.securityId),
                    lastSell = "${if (it.fromDividend) "最后分红" else "最后卖出"} ${InvestFormat.day(it.lastSellAt, zone, now)}",
                    realized = SignedText(InvestFormat.signedPlain(it.realizedTotalMinor), InvestFormat.tone(it.realizedTotalMinor)),
                )
            },
            noTrade = summary.noTrade.map { NoTradeUi(it, name(it), code(it)) },
        )
    }

    /** 占本组合市值的比例，单位 0.1%，0.5 远离 0；市值未知或组合市值不是正数时 null。 */
    private fun shareMille(mv: Long?, total: Long): Int? {
        if (mv == null || total <= 0) return null
        val scaled = BigInteger.valueOf(mv).abs().multiply(BigInteger.valueOf(2000)).add(BigInteger.valueOf(total)) // 2×(mv×1000)+total
        val half = scaled.divide(BigInteger.valueOf(total).multiply(BigInteger.TWO))
        return (if (mv < 0) -half.toLong() else half.toLong()).toInt()
    }

    private fun priceText(priceE8: Long?, etf: Boolean): String = priceE8?.let { InvestFormat.price(it, etf) } ?: NONE

    private companion object {
        const val NONE = "—"
    }
}
