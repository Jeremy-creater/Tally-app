package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import java.time.LocalDate
import java.time.LocalTime

/**
 * 两种“一页多笔”的人民币列表：(d) 某个标的的交易记录，(e) 按日期分组的成交列表。
 * 每笔是一个表头行（买卖、日期或名称）加两行“标签 值 标签 值”。
 */
internal object ListLayouts {
    private class Labels(val price: String, val amount: String, val qty: String, val last: String) {
        val all = listOf(price, amount, qty, last)
    }

    private val RECORDS = Labels("价格", "金额", "数量", "费用")
    private val FILLS = Labels("成交价格", "成交金额", "成交数量", "成交时间")

    // “建仓”同买入、“清仓”同卖出（F20-25）。
    private val RECORD_SIDE = Regex("^(买入|卖出|建仓|清仓)(.*)$")
    private val FILL_SIDE = Regex("^(.*?)(?:证券)?(买入|卖出|建仓|清仓)$")
    private val TRADE_WORDS = setOf("买入", "卖出")
    private val NAME_CODE = Regex("^(.*?[^\\d\\s])\\s*(\\d{6})$")

    /** 一笔的表头行。 */
    private class Head(
        val cells: List<Cell>,
        val type: TradeType?,
        val name: String?,
        val code: String?,
        val date: ScanDateTime?,
    ) {
        val y = cells.first().y
    }

    /** 一行两个“标签 值”。 */
    private class Row(val labels: List<Cell>) {
        val y = labels.first().y
    }

    private class Block(val head: Head?, val top: Row?, val bottom: Row?) {
        val firstY = head?.y ?: top?.y ?: bottom!!.y
        val lastY = bottom?.y ?: top?.y ?: head!!.y
    }

    fun isFills(page: Page): Boolean = page.cells.count { it.label in FILLS.all } >= 2

    fun isRecords(page: Page): Boolean =
        page.has(RECORDS.price, RECORDS.amount) && page.has(RECORDS.qty, RECORDS.last) &&
            (page.has("交易记录") || page.cells.any { it.label.startsWith("现价") } || recordHeads(page).any { it.date != null })

    private fun sideOf(word: String) = if (word == "卖出" || word == "清仓") TradeType.SELL else TradeType.BUY

    /** 同一行的归到一起：一行只算一笔。 */
    private fun byRow(cells: List<Cell>): List<List<Cell>> {
        val left = cells.toMutableList()
        val rows = mutableListOf<List<Cell>>()
        while (left.isNotEmpty()) {
            val row = left.filter { it.sameRow(left.first()) }
            left.removeAll(row)
            rows += row
        }
        return rows
    }

    private class Side(val cell: Cell, val word: String, val beside: Cell?, val date: ScanDateTime?)

    private fun recordSide(page: Page, cell: Cell): Side? {
        val (word, rest) = RECORD_SIDE.matchEntire(cell.label)?.destructured ?: return null
        // 日期和买卖字样可能粘在一个框里，也可能是旁边单独的框。
        val own = ScanValues.dateTime(rest)
        // “建仓日期 …”“清仓收益 …”是说明文字：这两个词后面接着别的字就不是表头（接着“买入”“卖出”的除外）。
        if (word !in TRADE_WORDS && rest.firstOrNull()?.isLetter() == true && TRADE_WORDS.none(rest::startsWith)) return null
        val beside = if (own != null) null else page.rightOf(cell).firstOrNull { ScanValues.dateTime(it.text) != null }
        return Side(cell, word, beside, own ?: ScanValues.dateTime(beside?.text))
    }

    private fun recordHeads(page: Page): List<Head> =
        byRow(page.cells.filter { recordSide(page, it) != null }).map { row ->
            val sides = row.map { recordSide(page, it)!! }
            // 同一行还有小标记时：买入、卖出优先，其次带日期的那个。
            val main = sides.sortedWith(compareBy<Side> { it.word !in TRADE_WORDS }.thenBy { it.date == null }).first()
            val dated = if (main.date != null) main else sides.firstOrNull { it.date != null } ?: main
            Head(listOfNotNull(main.cell, dated.beside), sideOf(main.word), null, null, dated.date)
        }

    private fun fillHeads(page: Page): List<Head> {
        val candidates = page.cells.filter { FILL_SIDE.matches(it.label) || nameAndCode(it) != null }
        return byRow(candidates).map { row ->
            val words = row.mapNotNull { FILL_SIDE.matchEntire(it.label)?.groupValues?.get(2) }
            val side = words.firstOrNull { it in TRADE_WORDS } ?: words.firstOrNull()
            val named = row.firstNotNullOfOrNull(::nameAndCode)
            Head(row, side?.let(::sideOf), named?.first, named?.second, null)
        }
    }

    private fun nameAndCode(cell: Cell): Pair<String, String>? {
        val text = FILL_SIDE.matchEntire(cell.text)?.groupValues?.get(1)?.trim() ?: cell.text
        val match = NAME_CODE.matchEntire(text) ?: return null
        return match.groupValues[1] to match.groupValues[2]
    }

    private fun rows(page: Page, first: String, second: String): List<Row> {
        val cells = page.labelled(first, second).toMutableList()
        val rows = mutableListOf<Row>()
        while (cells.isNotEmpty()) {
            val row = cells.filter { it.sameRow(cells.first()) }
            cells.removeAll(row)
            rows += Row(row)
        }
        return rows
    }

    private fun blocks(heads: List<Head>, tops: List<Row>, bottoms: List<Row>, h: Int): List<Block> {
        val freeHeads = heads.toMutableList()
        val freeBottoms = bottoms.toMutableList()
        fun takeHead(anchor: Int, reach: Int): Head? =
            freeHeads.lastOrNull { it.y < anchor && within(anchor - it.y, reach, h) }?.also { freeHeads.remove(it) }

        val result = mutableListOf<Block>()
        for (top in tops) {
            val bottom = freeBottoms.firstOrNull { it.y > top.y && within(it.y - top.y, 28, h) }
            if (bottom != null) freeBottoms.remove(bottom)
            result += Block(takeHead(top.y, 28), top, bottom)
        }
        for (bottom in freeBottoms) result += Block(takeHead(bottom.y, 45), null, bottom)
        // 只剩表头的一笔（下面被屏幕截掉了）：要带日期或代码才算，免得把“买入”“建仓”按钮当成一笔。
        freeHeads.filter { it.date != null || it.code != null }.forEach { result += Block(it, null, null) }
        return result.sortedBy { it.firstY }
    }

    fun records(page: Page): List<RecognizedTrade> {
        val title = title(page)
        val labelHeight = medianHeight(page.labelled(*RECORDS.all.toTypedArray()))
        val blocks = blocks(
            recordHeads(page), rows(page, RECORDS.price, RECORDS.amount), rows(page, RECORDS.qty, RECORDS.last), labelHeight,
        )
        return blocks.map { block ->
            val cells = Values(page, block, RECORDS, labelHeight)
            val fee = cells.of(RECORDS.last)
            trade(block, cells, name = title, code = null, date = block.head?.date?.date, time = block.head?.date?.time)
                .copy(feeMinor = ScanValues.feeMinor(ScanValues.number(fee?.text), ""))
        }
    }

    /** 标的名是“现价”上面正中的标题。 */
    private fun title(page: Page): String? {
        val current = page.cells.firstOrNull { it.label.startsWith("现价") } ?: return null
        return page.cells.lastOrNull {
            it.y < current.y && !within(current.y - it.y, 6, it.height) && within(current.y - it.y, 30, current.height) &&
                it.left < current.right && it.right > current.left && ScanValues.number(it.text) == null
        }?.text
    }

    fun fills(page: Page): List<RecognizedTrade> {
        val labelHeight = medianHeight(page.labelled(*FILLS.all.toTypedArray()))
        val blocks = blocks(
            fillHeads(page), rows(page, FILLS.price, FILLS.amount), rows(page, FILLS.qty, FILLS.last), labelHeight,
        )
        val dates = page.cells.filter { cell ->
            ScanValues.isDateOnly(cell.text) && page.cells.none { it !== cell && it.sameRow(cell) }
        }
        return blocks.mapIndexed { i, block ->
            // 日期头管它下面的几笔。中间空得放得下一个没认出来的日期头时，宁可不填日期。
            val header = dates.lastOrNull { it.y < block.firstY }
            val previous = blocks.getOrNull(i - 1)?.lastY?.takeIf { header != null && it > header.y }
            val near = header != null && within(block.firstY - (previous ?: header.y), if (previous == null) 40 else 45, labelHeight)
            val values = Values(page, block, FILLS, labelHeight)
            val time = ScanValues.time(values.of(FILLS.last)?.text)
            val date = if (near) ScanValues.dateTime(header!!.text)?.date else null
            trade(block, values, name = block.head?.name, code = block.head?.code, date = date, time = time)
        }
    }

    /** 这一笔两行标签各自的值。 */
    private class Values(private val page: Page, block: Block, val labels: Labels, private val h: Int) {
        private val byLabel: Map<String, Cell?> =
            (block.top?.labels.orEmpty() + block.bottom?.labels.orEmpty()).associate { it.label to valueOf(it, labels) }
        val used: List<Cell?> = block.top?.labels.orEmpty() + block.bottom?.labels.orEmpty() + byLabel.values

        fun of(label: String): Cell? = byLabel[label]

        // 紧挨着标签右边的那个框；下一个标签之后的、隔得太远的（另一列的值）都不要。
        private fun valueOf(label: Cell, labels: Labels): Cell? =
            page.rightOf(label).firstOrNull()?.takeIf { it.label !in labels.all && it.left - label.right <= 8 * h }
    }

    private fun trade(
        block: Block,
        values: Values,
        name: String?,
        code: String?,
        date: LocalDate?,
        time: LocalTime?,
    ): RecognizedTrade {
        val labels = values.labels
        val qty = ScanValues.qtyE8(ScanValues.number(values.of(labels.qty)?.text))
        val amount = ScanValues.amountMinor(ScanValues.number(values.of(labels.amount)?.text))
        val shown = ScanValues.priceE8(ScanValues.number(values.of(labels.price)?.text))
        val computed = if (shown == null) ScanValues.backPriceE8(amount, qty) else null
        return RecognizedTrade(
            name = name, code = code, type = block.head?.type,
            qtyE8 = qty, priceE8 = shown ?: computed, amountMinor = amount, feeMinor = null,
            currency = InvestCurrency.CNY, date = date, time = time, priceComputed = computed != null,
            source = rectOf(block.head?.cells.orEmpty() + values.used),
        )
    }
}
