package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CashLine
import app.tally.core.invest.InvestFormat
import app.tally.data.invest.InvestRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 构成页里的一行：名字和金额。 */
data class BreakdownLineUi(val label: String, val amount: String)

/** 一个币种的现金构成：[lines] 是各项，[balance] 是现金余额。 */
data class BreakdownCurrencyUi(val title: String, val lines: List<BreakdownLineUi>, val balance: String, val negative: Boolean)

data class CashBreakdownUi(
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val currencies: List<BreakdownCurrencyUi> = emptyList(),
    /** 净转入的来源：转入、期初资金、转出的合计，加上兑换里人民币换进来的减换出去的（折合本位币）。 */
    val principal: List<BreakdownLineUi> = emptyList(),
    val principalTitle: String = "",
    val hasCash: Boolean = false,
)

/**
 * 现金构成页（PRD F16-6）：每个币种的现金由哪几项加减得到，和净转入的来源。只写合计，不逐笔。
 * 数都由 core 的 [app.tally.core.invest.CashLedger]、[app.tally.core.invest.OverviewBuilder] 算，这里只换成文字。
 */
class InvestCashBreakdownViewModel(private val invest: InvestRepository) : ViewModel() {
    private val _state = MutableStateFlow(CashBreakdownUi())
    val state: StateFlow<CashBreakdownUi> = _state.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            _state.value = try {
                toUi(invest.snapshot())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CashBreakdownUi(loaded = true, failed = true)
            }
        }
    }

    private fun toUi(snapshot: app.tally.data.invest.InvestSnapshot): CashBreakdownUi {
        val book = snapshot.cashBook()
        if (!book.active) return CashBreakdownUi(loaded = true)
        val overview = app.tally.core.invest.OverviewBuilder.build(
            snapshot.overviewPortfolios(), snapshot.rates, 0L, java.time.ZoneOffset.UTC, book,
        )
        val cash = overview.cash
        val base = snapshot.base
        return CashBreakdownUi(
            loaded = true,
            hasCash = true,
            currencies = book.lines.map { line -> currency(line) },
            principalTitle = "净转入 ${InvestFormat.plain(cash?.principalMinor ?: 0, base)} 的来源（折合${base.nameZh}）",
            principal = listOf(
                BreakdownLineUi("转入、期初资金、转出（资金记录）", InvestFormat.signedPlain(cash?.principalRecordsMinor ?: 0)),
                BreakdownLineUi("兑换：人民币换进来的减换出去的", InvestFormat.signedPlain(cash?.principalExchangeMinor ?: 0)),
            ),
        )
    }

    private fun currency(l: CashLine): BreakdownCurrencyUi {
        fun add(e8: Long) = if (e8 == 0L) "0" else "+" + InvestFormat.plainE8NoSymbol(e8)
        fun sub(e8: Long) = if (e8 == 0L) "0" else "−" + InvestFormat.plainE8NoSymbol(e8)
        val lines = listOf(
            BreakdownLineUi("转入", add(l.transferInE8)),
            BreakdownLineUi("期初资金", add(l.openingE8)),
            BreakdownLineUi("兑换换入", add(l.exchangeInE8)),
            BreakdownLineUi("卖出拿回", add(l.sellE8)),
            BreakdownLineUi("现金分红", add(l.dividendE8)),
            BreakdownLineUi("买入花费", sub(l.buyE8)),
            BreakdownLineUi("兑换换出", sub(l.exchangeOutE8)),
            BreakdownLineUi("转出", sub(l.transferOutE8)),
        )
        return BreakdownCurrencyUi(l.currency.nameZh, lines, InvestFormat.plainE8(l.balanceE8, l.currency), l.balanceE8 < 0)
    }
}
