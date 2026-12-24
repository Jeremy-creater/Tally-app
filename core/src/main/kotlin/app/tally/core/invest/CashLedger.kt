package app.tally.core.invest

/** 一个组合币种下全部买入花费、卖出拿回（该币种的分，已含手续费）和现金分红。 */
data class TradeFlow(val currency: InvestCurrency, val buyMinor: Long, val sellMinor: Long, val dividendMinor: Long = 0)

/**
 * 一个币种的现金构成（F16-1、F16-6），金额都是放大 1e8 的整数。
 * [exchangeInE8]/[exchangeOutE8] 是兑换换入、换出（人民币以外的那一侧，进出账本现金）。
 * [extInE8] 是人民币换成别的币时花掉的人民币（算本金进来），[extOutE8] 是别的币换回人民币时拿回的人民币（算本金出去）：
 * 兑换里的人民币是银行卡，不动人民币现金（F16-3）。
 */
data class CashLine(
    val currency: InvestCurrency,
    val transferInE8: Long = 0,
    val openingE8: Long = 0,
    val transferOutE8: Long = 0,
    val exchangeInE8: Long = 0,
    val exchangeOutE8: Long = 0,
    val buyE8: Long = 0,
    val sellE8: Long = 0,
    val extInE8: Long = 0,
    val extOutE8: Long = 0,
    val dividendE8: Long = 0,
) {
    /** 现金余额：转入 + 期初资金 + 兑换换入 + 卖出拿回 + 现金分红 − 转出 − 兑换换出 − 买入花费；可以是负数。 */
    val balanceE8: Long
        get() = Math.subtractExact(
            sum(transferInE8, openingE8, exchangeInE8, sellE8, dividendE8),
            sum(transferOutE8, exchangeOutE8, buyE8),
        )

    /** 资金记录带来的净本金：转入 + 期初资金 − 转出。 */
    val recordsNetE8: Long get() = Math.subtractExact(Math.addExact(transferInE8, openingE8), transferOutE8)

    /** 兑换带来的净本金：花掉的人民币 − 拿回的人民币。 */
    val exchangeNetE8: Long get() = Math.subtractExact(extInE8, extOutE8)


    private fun sum(vararg v: Long): Long = v.fold(0L) { a, b -> Math.addExact(a, b) }
}

/** [active] 为假时没有任何资金记录、也没有兑换，总览不显示资金内容；[lines] 按 [InvestCurrency] 顺序，只列有发生额的币种。 */
data class CashBook(val active: Boolean, val lines: List<CashLine>)

/** 现金和本金的计算（F16-1、F16-4）：纯整数，合计放不进 Long 时抛 ArithmeticException。 */
object CashLedger {
    private const val MINOR_TO_E8 = 1_000_000L

    /** 被同币种更新的期初资金覆盖、不再计入的旧期初资金的 id。 */
    fun supersededOpeningIds(entries: List<CashEntry>): Set<Long> {
        val newest = entries.filter { it.kind == CashKind.OPENING }
            .groupBy { it.currency }
            .mapValues { (_, rows) -> rows.maxWith(compareBy<CashEntry>({ it.occurredAt }, { it.id })).id }
        return entries.filter { it.kind == CashKind.OPENING && newest[it.currency] != it.id }.mapTo(HashSet()) { it.id }
    }

    fun build(entries: List<CashEntry>, exchanges: List<Exchange>, trades: List<TradeFlow>): CashBook {
        val active = entries.isNotEmpty() || exchanges.isNotEmpty()
        if (!active) return CashBook(false, emptyList())
        val lines = HashMap<InvestCurrency, CashLine>()
        fun update(c: InvestCurrency, change: (CashLine) -> CashLine) {
            lines[c] = change(lines[c] ?: CashLine(c))
        }
        // 同币种有多条期初资金时只认最新一条，更早的不计（PRD F16-2）
        val superseded = supersededOpeningIds(entries)
        for (e in entries) if (e.id !in superseded) update(e.currency) {
            when (e.kind) {
                CashKind.IN -> it.copy(transferInE8 = Math.addExact(it.transferInE8, e.amountE8))
                CashKind.OUT -> it.copy(transferOutE8 = Math.addExact(it.transferOutE8, e.amountE8))
                CashKind.OPENING -> it.copy(openingE8 = Math.addExact(it.openingE8, e.amountE8))
            }
        }
        for (x in exchanges) {
            val from = Math.multiplyExact(x.fromMinor, MINOR_TO_E8)
            // 人民币那一侧是银行卡：不动现金，只动本金；另一侧进出现金。旧版本存下的 fromExternal、toExternal 标记不再起作用
            update(x.from) {
                if (x.from == InvestCurrency.CNY) it.copy(extInE8 = Math.addExact(it.extInE8, from))
                else it.copy(exchangeOutE8 = Math.addExact(it.exchangeOutE8, from))
            }
            update(x.to) {
                if (x.to == InvestCurrency.CNY) it.copy(extOutE8 = Math.addExact(it.extOutE8, x.toE8))
                else it.copy(exchangeInE8 = Math.addExact(it.exchangeInE8, x.toE8))
            }
        }
        for (t in trades) {
            if (t.buyMinor == 0L && t.sellMinor == 0L && t.dividendMinor == 0L) continue
            update(t.currency) {
                it.copy(
                    buyE8 = Math.addExact(it.buyE8, Math.multiplyExact(t.buyMinor, MINOR_TO_E8)),
                    sellE8 = Math.addExact(it.sellE8, Math.multiplyExact(t.sellMinor, MINOR_TO_E8)),
                    dividendE8 = Math.addExact(it.dividendE8, Math.multiplyExact(t.dividendMinor, MINOR_TO_E8)),
                )
            }
        }
        return CashBook(true, InvestCurrency.entries.mapNotNull { lines[it] })
    }

    /**
     * 一个组合里全部交易的花费和拿回：买入和期初持仓都算花费（成本 = 成交额/成本总额 + 手续费，期初持仓照买入扣现金，PRD F14-7），
     * 卖出算拿回（扣手续费），现金分红单独合计到账金额，份额分红不动现金。算不出金额的记录跳过。
     */
    fun tradeFlow(currency: InvestCurrency, trades: List<Trade>): TradeFlow {
        var buy = 0L
        var sell = 0L
        var dividend = 0L
        for (t in trades) {
            if (t.type == TradeType.DIVIDEND) continue
            val r = TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor, t.gross)
            if (r is TradeAmountsResult.Ok) {
                buy = Math.addExact(buy, r.amounts.cost)
                sell = Math.addExact(sell, r.amounts.proceeds)
                if (t.type == TradeType.CASH_DIVIDEND) dividend = Math.addExact(dividend, r.amounts.gross)
            }
        }
        return TradeFlow(currency, buy, sell, dividend)
    }
}

/**
 * 记一笔资金后，这一币种的现金和净转入变多少（放大 1e8 的整数，可正可负）。
 * [counts] 为假：这是一条被同币种更新的期初资金盖住的旧记录，保存后不算数。[supersedesOlder]：它是最新的期初资金，且同币种还有更早的期初资金被它盖住。
 */
data class CashEffect(val cashDeltaE8: Long, val principalDeltaE8: Long, val counts: Boolean, val supersedesOlder: Boolean)

object CashEffects {
    /** [existing] 是库里现有的全部资金记录；[editingId] 不为 null 时是改这一条（先拿掉旧的再放新的）；[draft] 是保存后的样子。合计放不进 Long 时抛 ArithmeticException。 */
    fun of(existing: List<CashEntry>, editingId: Long?, draft: CashEntry): CashEffect {
        val rest = existing.filter { it.id != editingId }
        val newId = editingId ?: Long.MAX_VALUE // 新记的 id 比谁都大
        val after = rest + draft.copy(id = newId)
        fun line(entries: List<CashEntry>): CashLine =
            CashLedger.build(entries, emptyList(), emptyList()).lines.firstOrNull { it.currency == draft.currency } ?: CashLine(draft.currency)
        val before = line(existing)
        val now = line(after)
        val counts = newId !in CashLedger.supersededOpeningIds(after)
        val supersedes = draft.kind == CashKind.OPENING && counts && rest.any { it.kind == CashKind.OPENING && it.currency == draft.currency }
        return CashEffect(
            cashDeltaE8 = Math.subtractExact(now.balanceE8, before.balanceE8),
            principalDeltaE8 = Math.subtractExact(now.recordsNetE8, before.recordsNetE8),
            counts = counts,
            supersedesOlder = supersedes,
        )
    }
}
