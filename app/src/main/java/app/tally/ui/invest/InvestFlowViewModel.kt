package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashKind
import app.tally.core.invest.CashLedger
import app.tally.core.invest.FlowEntry
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeRate
import app.tally.core.invest.FlowGroups
import app.tally.core.invest.mixed
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.TradeType
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.InvestSnapshot
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 流水里的一条资金记录（转入、转出、期初资金）。[amount] 带正负号和币种符号。 */
data class CashRowUi(val cashId: Long, val kind: CashKind, val title: String, val sub: String, val amount: String, val superseded: Boolean = false)

/** 流水里兑换卡的徽标：人民币换成别的币是转入，别的币换回人民币是转出，两边都不是人民币是兑换。 */
enum class ExchangeFlowKind { IN, OUT, SWAP }

/**
 * 流水里的一笔兑换：一张卡，点开进兑换编辑页（PRD F16-7）。人民币那一侧是银行卡，不当作账本里的钱：
 * [amount] 是账本里进来或出去的那个币（SWAP 时是换入的那个）；[detail] 在第二行右边：汇率和花费 / 拿回的人民币，
 * SWAP 时多写转出的那个币。
 */
data class ExchangeFlowRowUi(
    val exchangeId: Long,
    val kind: ExchangeFlowKind,
    val title: String,
    val amount: String,
    val sub: String,
    val detail: String,
)

/** 流水里的一条：交易、资金记录或兑换。 */
sealed interface FlowItemUi {
    val key: String

    data class OfTrade(val row: TradeRowUi) : FlowItemUi {
        override val key get() = "t${row.tradeId}"
    }

    data class OfCash(val row: CashRowUi) : FlowItemUi {
        override val key get() = "c${row.cashId}"
    }

    data class OfExchange(val row: ExchangeFlowRowUi) : FlowItemUi {
        override val key get() = "exchange-${row.exchangeId}"
    }
}

/** 流水的筛选：全部、只看买卖（交易）、只看资金。 */
enum class FlowFilter(val label: String) { ALL("全部"), TRADES("买卖"), CASH("资金") }

/** 流水里的一个月：标题“2026年12月”、笔数“3 笔”和这个月的交易、资金记录。 */
data class FlowMonthUi(val title: String, val count: String, val items: List<FlowItemUi>)

/** 流水页要显示的东西。[loaded] 为假时还没读完；[failed] 读取出错；[hasCash] 有资金记录时才显示筛选。 */
data class InvestFlowUi(
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val months: List<FlowMonthUi> = emptyList(),
    val filter: FlowFilter = FlowFilter.ALL,
    val hasCash: Boolean = false,
)

/**
 * 流水页（PRD F12，效果图 ⑩）：全部组合的交易按月列出，分组和排序用 core 的 [FlowGroups]。
 * 副标题是时间和组合名，卖出再带这一笔的已实现盈亏。时间用账本的时钟 [clock]。读取出错时给提示，不让 App 退出。
 */
class InvestFlowViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(InvestFlowUi())
    val state: StateFlow<InvestFlowUi> = _state.asStateFlow()

    private var reading: Job? = null
    private var last: InvestSnapshot? = null
    private var filter = FlowFilter.ALL

    /** 换筛选：用上次读到的数据重画。 */
    fun setFilter(next: FlowFilter) {
        filter = next
        val snapshot = last ?: return
        _state.value = toUi(snapshot, clock())
    }

    /** 重读（进页面、改删交易回来时）；先留着旧内容。 */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch {
            _state.value = try {
                val snapshot = invest.snapshot()
                last = snapshot
                toUi(snapshot, clock())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                InvestFlowUi(loaded = true, failed = true)
            }
        }
    }

    private fun toUi(snapshot: InvestSnapshot, now: Long): InvestFlowUi {
        val owners = snapshot.portfolios
            .flatMap { p -> p.securities.map { it.security.id to (p.portfolio to it) } }
            .toMap()
        val hasCash = snapshot.cash.isNotEmpty() || snapshot.exchanges.isNotEmpty()
        val effective = if (hasCash) filter else FlowFilter.ALL
        val trades = if (effective == FlowFilter.CASH) emptyList() else owners.values.flatMap { it.second.trades }
        val cash = if (effective == FlowFilter.TRADES) emptyList() else snapshot.cash
        val exchanges = if (effective == FlowFilter.TRADES) emptyList() else snapshot.exchanges
        val realizedBySell = owners.values
            .flatMap { it.second.metrics.position.sells }
            .associate { it.tradeId to it.realizedMinor }
        val superseded = CashLedger.supersededOpeningIds(snapshot.cash)
        val months = FlowGroups.mixed(trades, cash, zone, exchanges).map { group ->
            FlowMonthUi(
                title = InvestFormat.monthHeader(group.month),
                count = InvestFormat.tradeCount(group.entries.size),
                items = group.entries.map { entry ->
                    if (entry is FlowEntry.OfCash) return@map FlowItemUi.OfCash(cashRow(entry.cash, now, entry.cash.id in superseded))
                    if (entry is FlowEntry.OfExchange) return@map FlowItemUi.OfExchange(exchangeRow(entry.exchange, now))
                    val t = (entry as FlowEntry.OfTrade).trade
                    val (portfolio, s) = owners.getValue(t.securityId)
                    val realized = if (t.type == TradeType.SELL) {
                        " · 已实现 ${InvestFormat.signedPlain(realizedBySell.getValue(t.id))}"
                    } else {
                        ""
                    }
                    FlowItemUi.OfTrade(
                        tradeRow(s.security, t, portfolio.currency, InvestFormat.dateTime(t.occurredAt, zone, now), " · ${portfolio.name}$realized"),
                    )
                },
            )
        }
        return InvestFlowUi(loaded = true, months = months, filter = effective, hasCash = hasCash)
    }

    private fun exchangeRow(x: Exchange, now: Long): ExchangeFlowRowUi {
        val channel = if (x.channel.isEmpty()) "" else " · ${x.channel}"
        val fromE8 = Math.multiplyExact(x.fromMinor, 1_000_000L)
        val rate = "汇率 ${ExchangeRate.display(ExchangeRate.of(x))}"
        val kind = when {
            x.from == InvestCurrency.CNY -> ExchangeFlowKind.IN
            x.to == InvestCurrency.CNY -> ExchangeFlowKind.OUT
            else -> ExchangeFlowKind.SWAP
        }
        return ExchangeFlowRowUi(
            exchangeId = x.id,
            kind = kind,
            title = when (kind) {
                ExchangeFlowKind.IN -> "换入 ${x.to.nameZh}"
                ExchangeFlowKind.OUT -> "换出 ${x.from.nameZh}"
                ExchangeFlowKind.SWAP -> "${x.from.nameZh} → ${x.to.nameZh}"
            },
            amount = when (kind) {
                ExchangeFlowKind.OUT -> "−" + InvestFormat.plainE8(fromE8, x.from)
                else -> "+" + InvestFormat.plainE8(x.toE8, x.to)
            },
            sub = InvestFormat.dateTime(x.occurredAt, zone, now) + channel,
            detail = when (kind) {
                ExchangeFlowKind.IN -> "$rate · 花费 ${InvestFormat.plainE8(fromE8, x.from)}"
                ExchangeFlowKind.OUT -> "$rate · 拿回 ${InvestFormat.plainE8(x.toE8, x.to)}"
                ExchangeFlowKind.SWAP -> "转出 −${InvestFormat.plainE8(fromE8, x.from)} · $rate"
            },
        )
    }

    private fun cashRow(c: CashEntry, now: Long, superseded: Boolean): CashRowUi {
        val channel = if (c.channel.isEmpty()) "" else " · ${c.channel}"
        val sign = if (c.kind == CashKind.OUT) "−" else "+"
        return CashRowUi(
            cashId = c.id,
            kind = c.kind,
            title = when (c.kind) {
                CashKind.IN -> "转入 ${c.currency.nameZh}"
                CashKind.OUT -> "转出 ${c.currency.nameZh}"
                CashKind.OPENING -> "期初资金 ${c.currency.nameZh}"
            },
            sub = InvestFormat.dateTime(c.occurredAt, zone, now) + channel + if (superseded) " · 已被更新的期初覆盖，不计入" else "",
            amount = sign + InvestFormat.plainE8(c.amountE8, c.currency),
            superseded = superseded,
        )
    }
}
