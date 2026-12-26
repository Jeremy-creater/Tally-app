package app.tally.ui.invest

import java.math.RoundingMode
import java.math.BigDecimal
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CashOverview
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.Overview
import app.tally.core.invest.OverviewBuilder
import app.tally.core.invest.Tone
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.InvestSnapshot
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 藏起来时代替数字显示的字。 */
internal const val MASK = "****"

/** 首页卡里的一个数：文字和涨跌。 */
data class SignedText(val text: String, val tone: Tone)

/** 总览上的一个组合：市值和盈亏按组合币种；[shareMille] 缺汇率时为 null。 */
data class OverviewRowUi(
    val portfolioId: Long,
    val name: String,
    val currency: InvestCurrency,
    val colorKey: String,
    val shareMille: Int?,
    val targetBp: Int?,
    val shares: String,
    val marketValue: String,
    val pl: SignedText,
)

/** 圆环图例的一项；缺汇率时 [mille] 为 null，显示“—”。 */
data class ShareUi(val label: String, val mille: Int?, val colorKey: String)

/** “各币种合计”的一格；本位币没有 [rate] 这一行。 */
data class CurrencyTotalUi(val code: String, val total: String, val rate: String?)

/** 首页卡里的一格：标签和数。 */
data class HeroStat(val label: String, val value: SignedText)

/** “仓位 vs 现金”里一个币种：横条上持仓占的比例 [holdingsBp]（0.01%，null 不画条）。 */
data class PositionUi(
    val code: String,
    val total: String,
    val holdings: String,
    val holdingsShare: String,
    val cash: String,
    val cashShare: String,
    val holdingsBp: Int?,
)

/** “现金余额”里的一格。[negative] 为真时余额用红字提醒。 */
data class CashBalanceUi(val code: String, val rate: String?, val balance: String, val sub: String?, val negative: Boolean)

/** 有资金记录时总览多出来的内容（F16-5）。 */
data class CashUi(
    /** 首页卡下面的小字：持仓浮动盈亏、今年已实现。 */
    val holdingsLine: String,
    val positions: List<PositionUi>,
    val balances: List<CashBalanceUi>,
    /** 汇兑盈亏（F18-2）。 */
    val fx: SignedText,
)

/** 总览页要显示的东西。[loaded] 为假时还没读完；[failed] 为真时读取出错，其他内容都不显示。 */
data class InvestOverviewUi(
    val loaded: Boolean = false,
    val failed: Boolean = false,
    /** 金额和百分比藏着（显示成 ****），目标占比照常。 */
    val hidden: Boolean = false,
    val title: String = "",
    val total: String = "",
    val pl: SignedText = SignedText("", Tone.FLAT),
    val returnRate: SignedText = SignedText("", Tone.FLAT),
    val realized: SignedText = SignedText("", Tone.FLAT),
    /** 首页卡的三格；没有资金记录时是 浮动盈亏 / 收益率 / 今年已实现，有时是 总盈亏 / 总收益率 / 净转入。 */
    val heroStats: List<HeroStat> = emptyList(),
    val cash: CashUi? = null,
    val priceUpdated: String? = null,
    val missingBanner: String? = null,
    val firstMissing: InvestCurrency? = null,
    val ringLabel: String = "",
    val ringValue: String = "",
    val byPortfolio: List<ShareUi> = emptyList(),
    val byCurrency: List<ShareUi> = emptyList(),
    val rows: List<OverviewRowUi> = emptyList(),
    val currencies: List<CurrencyTotalUi> = emptyList(),
)

/**
 * 总览页（PRD F12-7，效果图 ④ ⑯）：读整本账本的快照，用 core 的 [OverviewBuilder] 算，这里只换成文字。
 * 时间用账本的时钟 [clock]（不用系统时钟）。读取出错时给提示，不让 App 退出。
 * 眼睛按钮藏起金额（D21）：藏的时候给界面的文字里就没有金额，不是画的时候盖住。
 */
class InvestOverviewViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _state = MutableStateFlow(InvestOverviewUi())
    val state: StateFlow<InvestOverviewUi> = _state.asStateFlow()

    private var reading: Job? = null

    fun refresh() {
        reading?.cancel() // 只要最后一次读到的
        reading = viewModelScope.launch {
            _state.value = try {
                val snapshot = invest.snapshot()
                val now = clock()
                toUi(snapshot, OverviewBuilder.build(snapshot.overviewPortfolios(), snapshot.rates, now, zone, snapshot.cashBook()), now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                InvestOverviewUi(loaded = true, failed = true)
            }
        }
    }

    /** 点眼睛按钮：记到账本里再重读。没记成就按库里实际的显示。 */
    fun toggleAmounts() {
        viewModelScope.launch {
            try {
                invest.toggleAmountsHidden()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Tally", "cannot remember hidden amounts", e)
            }
            refresh()
        }
    }

    private fun toUi(snapshot: InvestSnapshot, o: Overview, now: Long): InvestOverviewUi {
        val hidden = snapshot.amountsHidden
        fun amount(text: String): String = if (hidden) MASK else text
        // 藏起来时连涨跌色也不给，免得从红绿看出盈亏
        fun rate(bp: Long?): SignedText =
            if (hidden) SignedText(MASK, Tone.FLAT) else SignedText(InvestFormat.percent(bp), InvestFormat.tone(bp ?: 0))
        fun alone(value: Long): SignedText =
            if (hidden) SignedText(MASK, Tone.FLAT) else SignedText(InvestFormat.signedPlain(value), InvestFormat.tone(value))

        val entities = snapshot.portfolios.associate { it.portfolio.id to it.portfolio }
        val summaries = snapshot.overviewPortfolios().associate { it.portfolioId to it.summary }
        val cashOverview = o.cash
        val rows = o.portfolios.mapIndexed { i, p ->
            val entity = entities.getValue(p.portfolioId)
            val summary = summaries.getValue(p.portfolioId)
            val mille = o.assetShareMille(p.portfolioId)
            val target = p.targetBp?.let { "目标 ${it / 100}%" } ?: "没设目标"
            OverviewRowUi(
                portfolioId = p.portfolioId,
                name = entity.name,
                currency = p.currency,
                colorKey = entity.colorKey ?: defaultColor(i),
                shareMille = mille,
                targetBp = p.targetBp,
                shares = "实际 ${amount(InvestFormat.shareWhole(mille))} · $target",
                marketValue = amount(InvestFormat.plain(p.marketValueMinor, p.currency)),
                pl = if (hidden) {
                    SignedText("$MASK · $MASK", Tone.FLAT)
                } else {
                    SignedText(
                        "${InvestFormat.signedPlain(summary.plMinor)} · ${InvestFormat.percent(summary.returnBp)}",
                        InvestFormat.tone(summary.plMinor),
                    )
                },
            )
        }
        val excluded = if (o.missing.isEmpty()) "" else "（不含${o.missing.joinToString("、") { it.nameZh }}组合）"
        return InvestOverviewUi(
            loaded = true,
            hidden = hidden,
            title = "总资产 · 折合${o.base.nameZh}$excluded",
            total = amount(InvestFormat.plain(cashOverview?.assetsMinor ?: o.totalMinor, o.base)),
            pl = alone(o.plMinor),
            returnRate = rate(o.returnBp),
            realized = alone(o.realizedThisYearMinor),
            heroStats = heroStats(o, ::alone, ::rate, ::amount),
            cash = cashOverview?.let { cashUi(o, it, ::amount, alone(it.fxPlMinor)) },
            priceUpdated = priceLine(o, now),
            missingBanner = o.missing.takeIf { it.isNotEmpty() }
                ?.let { list -> "未计入：${list.joinToString("、") { it.code }}（没填参考汇率）" },
            firstMissing = o.missing.firstOrNull(),
            ringLabel = "${rows.size} 个组合",
            ringValue = amount(InvestFormat.compactWan(cashOverview?.assetsMinor ?: o.totalMinor, o.base)),
            byPortfolio = rows.map { ShareUi(it.name, it.shareMille, it.colorKey) } +
                (cashOverview?.cash.orEmpty().mapIndexed { i, c -> ShareUi("现金·${c.currency.nameZh}", cashOverview!!.cashShares[i], "cash$i") }),
            byCurrency = if (cashOverview != null) {
                cashOverview.currencyShares.mapIndexed { i, (c, share) -> ShareUi(c.code, share, defaultColor(i)) }
            } else {
                o.currencies.mapIndexed { i, c -> ShareUi(c.currency.code, c.shareMille, defaultColor(i)) }
            },
            rows = rows,
            currencies = o.currencies.map { c ->
                val rate = c.rateE6
                CurrencyTotalUi(
                    code = c.currency.code,
                    total = amount(InvestFormat.plain(c.marketValueMinor, c.currency)),
                    rate = when {
                        c.currency == o.base -> null
                        rate == null -> "没填参考汇率"
                        else -> "参考汇率 ${rateText(rate)}"
                    },
                )
            },
        )
    }

    /** 首页卡的三格（F16-5）：没有资金时和 0.9.5 一样；有资金时换成 总盈亏 / 总收益率 / 净转入。 */
    private fun heroStats(
        o: Overview,
        alone: (Long) -> SignedText,
        rate: (Long?) -> SignedText,
        amount: (String) -> String,
    ): List<HeroStat> {
        val cash = o.cash
        if (cash == null) {
            return listOf(
                HeroStat("浮动盈亏", alone(o.plMinor)),
                HeroStat("收益率", rate(o.returnBp)),
                HeroStat("今年已实现", alone(o.realizedThisYearMinor)),
            )
        }
        return listOf(
            HeroStat("总盈亏", alone(cash.plMinor)),
            HeroStat("总收益率", rate(cash.returnBp)),
            HeroStat("净转入", SignedText(amount(InvestFormat.plainNoSymbol(cash.principalMinor)), Tone.FLAT)),
        )
    }

    private fun cashUi(o: Overview, cash: CashOverview, amount: (String) -> String, fx: SignedText): CashUi {
        fun bp(v: Int): String = "${v / 100}.${(v % 100).toString().padStart(2, '0')}%"
        val positions = cash.positions.map { p ->
            val total = InvestFormat.plain(Math.addExact(p.holdingsMinor, toMinor(p.cashE8)), p.currency)
            PositionUi(
                code = p.currency.nameZh,
                total = amount("合计 $total"),
                holdings = "持仓 " + amount(InvestFormat.plainNoSymbol(p.holdingsMinor)),
                holdingsShare = p.holdingsBp?.let { amount(bp(it)) } ?: "",
                cash = "现金 " + amount(InvestFormat.plainNoSymbol(toMinor(p.cashE8))),
                cashShare = p.cashBp?.let { amount(bp(it)) } ?: "",
                holdingsBp = p.holdingsBp,
            )
        }
        // 总览里只显示 2 位小数，完整小数在构成页（F18-3）
        val balances = cash.cash.map { c ->
            val foreign = c.currency != o.base
            val sub = when {
                !foreign -> null
                c.baseMinor == null -> "没填参考汇率"
                else -> "折合 ${amount(InvestFormat.plain(c.baseMinor!!, o.base))}"
            }
            val rate = if (foreign) c.rateE6?.let { "汇率 ${rateText(it)}" } else null
            CashBalanceUi(c.currency.code, rate, amount(InvestFormat.plain(toMinor(c.balanceE8), c.currency)), sub, negative = c.balanceE8 < 0)
        }
        val summaryLine = "持仓浮动盈亏 ${InvestFormat.signedPlain(o.plMinor)} · 今年已实现 ${InvestFormat.signedPlain(o.realizedThisYearMinor)}"
        return CashUi(amount(summaryLine), positions, balances, fx)
    }

    /** 放大 1e8 的金额四舍五入到分（0.5 远离 0）。 */
    private fun toMinor(e8: Long): Long = BigDecimal.valueOf(e8, 6).setScale(0, RoundingMode.HALF_UP).longValueExact()

    /** 没有持仓时不显示这一行。 */
    private fun priceLine(o: Overview, now: Long): String? {
        val at = o.priceUpdatedAt ?: return if (o.pricePartial) "现价还没填过" else null
        val partial = if (o.pricePartial) " · 部分未填" else ""
        return "现价更新于 ${InvestFormat.dateTime(at, zone, now)}$partial"
    }

    private fun defaultColor(index: Int): String = DEFAULT_COLORS[index % DEFAULT_COLORS.size]

    private companion object {
        /** 没选颜色的组合按顺序用这几种（效果图 ④ 的顺序）。 */
        val DEFAULT_COLORS = listOf("blue", "purple", "orange", "teal", "rose")
    }
}
