package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import kotlin.math.abs

/** 交易所的三种详情页。 */
internal object DetailLayouts {
    private val FAILED = Regex("^(订单|交易|支付|定投)?(已)?(失败|撤单|撤销|取消)$|^(订单|交易)?(处理中|进行中)$")
    private val FAILED_STATUS = Regex("失败|撤|取消|处理中|进行中")
    private val SYMBOL = Regex("^[A-Za-z][A-Za-z0-9]{0,14}$")

    private val AMOUNT_HEAD = Regex("^金额\\((USDT|USDC|USD)\\)$")
    private val PRICE_HEAD = Regex("^价格\\((USDT|USDC|USD)\\)$")
    private val QTY_HEAD = Regex("^到账数量(?:\\(([A-Za-z0-9]+)\\))?$")

    private fun failed(page: Page) = page.cells.any { FAILED.matches(it.label) }

    private val SELL_WORDS = listOf("卖出", "清仓")
    private val BUY_WORDS = listOf("买入", "建仓")

    /** 定投页本来没有买卖字样，按买入（F20-2）；页面上出现卖出、清仓、赎回就不猜，留给用户选。 */
    private fun planType(page: Page): TradeType? =
        TradeType.BUY.takeUnless { page.cells.any { cell -> (SELL_WORDS + "赎回").any { it in cell.label } } }

    // ---- (a) 定投订单详情：一页多个币，列名在上、值在下 ----

    fun isOrder(page: Page): Boolean =
        page.cells.any { QTY_HEAD.matches(it.label) } ||
            (page.has("订单时间") && page.cells.any { AMOUNT_HEAD.matches(it.label) })

    private class AmountPart(val head: Cell, val symbol: Cell?, val value: Cell?)

    private class CoinPart(val anchor: Cell, val priceHead: Cell?, val qtyHead: Cell?, val price: Cell?, val qty: Cell?) {
        val symbol: String? get() = qtyHead?.let { QTY_HEAD.matchEntire(it.label)!!.groupValues[1].ifEmpty { null } }
    }

    fun order(page: Page): List<RecognizedTrade> {
        if (failed(page)) return emptyList()
        fun isHead(c: Cell) =
            AMOUNT_HEAD.matches(c.label) || PRICE_HEAD.matches(c.label) || QTY_HEAD.matches(c.label) || c.label == "币种"

        val heads = page.cells.filter(::isHead)
        val h = medianHeight(heads)
        fun under(head: Cell) = page.cells.filter { !isHead(it) && !within(it.y - head.y, 6, h) && it.y > head.y && within(it.y - head.y, 25, h) }
        fun valueUnder(head: Cell?) = head?.let { top ->
            under(top).firstOrNull { it.left < top.right && it.right > top.left && ScanValues.number(it.text)?.unit == "" }
        }

        val amounts = heads.filter { AMOUNT_HEAD.matches(it.label) }.map { head ->
            val symbol = under(head).firstOrNull { it.right <= head.left && SYMBOL.matches(it.text) }
            AmountPart(head, symbol, valueUnder(head))
        }
        val coins = mutableListOf<CoinPart>()
        val coinHeads = heads.filter { PRICE_HEAD.matches(it.label) || QTY_HEAD.matches(it.label) }.toMutableList()
        while (coinHeads.isNotEmpty()) {
            val anchor = coinHeads.first()
            val row = coinHeads.filter { it.sameRow(anchor) }
            coinHeads.removeAll(row)
            val price = row.firstOrNull { PRICE_HEAD.matches(it.label) }
            val qty = row.firstOrNull { QTY_HEAD.matches(it.label) }
            coins += CoinPart(anchor, price, qty, valueUnder(price), valueUnder(qty))
        }

        // “完成”时间优先；没有就用订单时间（只有日期）。“释放”时间不用。
        val time = ScanValues.dateTime(page.valueOf("完成")?.text) ?: ScanValues.dateTime(page.valueOf("订单时间")?.text)

        val pairs = mutableListOf<Pair<AmountPart?, CoinPart?>>()
        val free = coins.toMutableList()
        amounts.forEachIndexed { i, amount ->
            val next = amounts.getOrNull(i + 1)?.head?.y ?: Int.MAX_VALUE
            val coin = free.firstOrNull {
                val symbol = amount.symbol?.text
                it.anchor.y > amount.head.y && it.anchor.y < next && within(it.anchor.y - amount.head.y, 50, h) &&
                    (symbol == null || it.symbol == null || it.symbol.equals(symbol, ignoreCase = true))
            }
            if (coin != null) free.remove(coin)
            pairs += amount to coin
        }
        free.forEach { pairs += null to it }

        return pairs.mapNotNull { (amount, coin) ->
            val symbol = amount?.symbol?.text ?: coin?.symbol
            val qty = ScanValues.qtyE8(ScanValues.number(coin?.qty?.text))
            val amountMinor = ScanValues.amountMinor(ScanValues.number(amount?.value?.text))
            val shownPrice = ScanValues.priceE8(ScanValues.number(coin?.price?.text))
            if (symbol == null && qty == null && amountMinor == null && shownPrice == null) return@mapNotNull null
            val unit = (amount?.head?.label?.let { AMOUNT_HEAD.matchEntire(it) } ?: coin?.priceHead?.label?.let { PRICE_HEAD.matchEntire(it) })
                ?.groupValues?.get(1)
            val computed = if (shownPrice == null) ScanValues.backPriceE8(amountMinor, qty) else null
            RecognizedTrade(
                name = symbol, code = symbol, type = planType(page),
                qtyE8 = qty, priceE8 = shownPrice ?: computed, amountMinor = amountMinor, feeMinor = null,
                currency = unit?.let(ScanValues::stableCoin) ?: InvestCurrency.USDT,
                date = time?.date, time = time?.time, priceComputed = computed != null,
                source = rectOf(listOf(amount?.head, amount?.symbol, amount?.value, coin?.priceHead, coin?.qtyHead, coin?.price, coin?.qty)),
            )
        }.sortedBy { it.source.top }
    }

    // ---- (b) 定投计划详情：标签在左、值在右，没有成交价 ----

    fun isPlan(page: Page): Boolean = page.has("每期定投金额") || (page.has("购买数量") && page.has("交易日期"))

    fun plan(page: Page): List<RecognizedTrade> {
        val status = page.valueOf("状态")?.text
        if (status != null && FAILED_STATUS.containsMatchIn(status)) return emptyList()
        val amountCell = page.valueOf("每期定投金额")
        val qtyCell = page.valueOf("购买数量")
        val feeCell = page.valueOf("交易手续费")
        val timeCell = page.valueOf("交易日期")
        val amount = ScanValues.number(amountCell?.text)
        val bought = ScanValues.number(qtyCell?.text)
        val currency = amount?.unit?.let(ScanValues::stableCoin) ?: InvestCurrency.USDT
        val symbol = bought?.unit?.takeIf(SYMBOL::matches)
        val qty = ScanValues.qtyE8(bought)
        val amountMinor = ScanValues.amountMinor(amount)
        val price = ScanValues.backPriceE8(amountMinor, qty)
        val time = ScanValues.dateTime(timeCell?.text)
        return listOf(
            RecognizedTrade(
                name = symbol, code = symbol, type = planType(page),
                qtyE8 = qty, priceE8 = price, amountMinor = amountMinor,
                feeMinor = ScanValues.feeMinor(ScanValues.number(feeCell?.text), currency.code),
                currency = currency, date = time?.date, time = time?.time, priceComputed = price != null,
                source = rectOf(listOf(amountCell, qtyCell, feeCell, timeCell)),
            ),
        )
    }

    // ---- (c) Alpha 详情 ----

    fun isAlpha(page: Page): Boolean = page.has("预计收款金额") || (page.has("均价") && page.has("订单ID", "类型"))

    fun alpha(page: Page): List<RecognizedTrade> {
        if (failed(page)) return emptyList()
        // 页面顶部的两个大数字（“+币” / “-USDT”）在所有标签上面。
        val firstLabel = page.labelled("订单ID", "类型", "预计收款金额", "均价").minOf { it.y }
        val headers = page.cells.filter { it.y < firstLabel }
            .mapNotNull { cell -> ScanValues.number(cell.text)?.takeIf { it.sign != null }?.let { cell to it } }
        val coinHeader = headers.firstOrNull { SYMBOL.matches(it.second.unit) && ScanValues.stableCoin(it.second.unit) == null }
        val cashHeader = headers.firstOrNull { ScanValues.stableCoin(it.second.unit) != null }

        val estimateCell = page.valueOf("预计收款金额")
        val estimate = ScanValues.number(estimateCell?.text)
        val estimateCoin = estimate?.takeIf { SYMBOL.matches(it.unit) && ScanValues.stableCoin(it.unit) == null }
        val estimateCash = estimate?.takeIf { ScanValues.stableCoin(it.unit) != null }

        val kindCell = page.valueOf("类型")
        // 方向依次看：类型、币的正负号和预计收款的单位、钱的正负号；都没认到就留空让用户选。
        val direction = when {
            SELL_WORDS.any { kindCell?.text?.contains(it) == true } -> TradeType.SELL
            BUY_WORDS.any { kindCell?.text?.contains(it) == true } -> TradeType.BUY
            coinHeader?.second?.negative == true || estimateCash != null -> TradeType.SELL
            coinHeader != null || estimateCoin != null -> TradeType.BUY
            cashHeader != null -> if (cashHeader.second.negative) TradeType.BUY else TradeType.SELL
            else -> null
        }
        val selling = direction == TradeType.SELL

        // 买入：8 位小数的预计数量和顶部 6 位的对得上才用它；卖出的预计金额是钱，数量只看顶部。
        val headerQty = ScanValues.qtyE8(coinHeader?.second)
        val estimateQty = if (selling) null else ScanValues.qtyE8(estimateCoin)
        val disagrees = headerQty != null && estimateQty != null &&
            abs(roundTo6(estimateQty) - roundTo6(headerQty)) > 0
        val qty = if (disagrees) headerQty else estimateQty ?: headerQty

        val priceCell = page.valueOf("均价")
        val average = ScanValues.number(priceCell?.text)
        val amountMinor = ScanValues.amountMinor(cashHeader?.second ?: estimateCash.takeIf { selling })
        val shownPrice = ScanValues.priceE8(average)
        val computed = if (shownPrice == null) ScanValues.backPriceE8(amountMinor, qty) else null
        val currency = listOfNotNull(average?.unit, cashHeader?.second?.unit).firstNotNullOfOrNull(ScanValues::stableCoin)
            ?: InvestCurrency.USDT
        val symbol = coinHeader?.second?.unit ?: estimateCoin?.unit
        val feeCell = page.valueOf("交易手续费")
        val timeCell = page.valueOf("更新时间")
        val time = ScanValues.dateTime(timeCell?.text)
        return listOf(
            RecognizedTrade(
                name = symbol, code = symbol, type = direction,
                qtyE8 = qty, priceE8 = shownPrice ?: computed, amountMinor = amountMinor,
                feeMinor = ScanValues.feeMinor(ScanValues.number(feeCell?.text), currency.code),
                currency = currency, date = time?.date, time = time?.time,
                priceComputed = computed != null, quantityDisagrees = disagrees,
                source = rectOf(listOf(coinHeader?.first, cashHeader?.first, kindCell, estimateCell, priceCell, feeCell, timeCell)),
            ),
        )
    }

    private fun roundTo6(qtyE8: Long) = (qtyE8 + 50) / 100
}
