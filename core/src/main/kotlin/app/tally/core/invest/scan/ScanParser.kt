package app.tally.core.invest.scan

import app.tally.core.ocr.TextLine

/**
 * 版面解析（F20-2）：把一张图上认出的文字框按位置配成一笔笔交易。
 * 只认见过的五类版式，认不出的返回空列表。一笔里缺的项就是缺，不借用旁边那笔的值。
 * 只按相对位置判断，所以和图的大小、框给出的顺序无关。
 */
object ScanParser {
    fun parse(lines: List<TextLine>): List<RecognizedTrade> {
        val page = Page(lines)
        return when {
            ListLayouts.isFills(page) -> ListLayouts.fills(page)
            DetailLayouts.isAlpha(page) -> DetailLayouts.alpha(page)
            DetailLayouts.isPlan(page) -> DetailLayouts.plan(page)
            DetailLayouts.isOrder(page) -> DetailLayouts.order(page)
            ListLayouts.isRecords(page) -> ListLayouts.records(page)
            else -> emptyList()
        }
    }
}
