package app.tally.core.invest.scan

import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.TradeType
import app.tally.core.ocr.OcrEngine
import app.tally.core.ocr.modelDirectory
import app.tally.core.ocr.testImage
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** INT-1：假数据合成图 → 真识别引擎 → 版面解析 → 核对规则，整条链路逐项核对。 */
class ScanImageIntegrationTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDate.of(2026, 12, 11).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
    private val library = ScanLibrary(
        listOf(PortfolioRef(1, InvestCurrency.CNY), PortfolioRef(2, InvestCurrency.USDT)),
        emptyList(),
    )

    private data class Expected(
        val name: String?,
        val type: TradeType?,
        val qty: String,
        val price: String,
        val amountMinor: Long?,
        val fee: String,
        val date: LocalDate?,
        val totalMinor: Long?,
        val check: AmountCheck,
    )

    private fun run(image: String): List<Expected> = OcrEngine.fromDirectory(modelDirectory).use { engine ->
        val drafts = ScanParser.parse(engine.recognize(testImage(image))).map { ReviewRules.draft(it, library) }
        drafts.zip(ReviewRules.review(drafts, library, now, zone)).map { (d, r) ->
            Expected(d.recognizedName, d.type, d.quantity, r.price, d.shownAmountMinor, r.fee, d.date, r.totalMinor, r.amountCheck)
        }
    }

    @Test
    fun `a record list image becomes exact rows`() {
        assertEquals(
            listOf(
                Expected("示例科技", TradeType.BUY, "300", "2.5", 75_000, "0.20", LocalDate.of(2026, 3, 9), 75_020, AmountCheck.MATCH),
                Expected("示例科技", TradeType.SELL, "110", "3", 33_000, "0.22", LocalDate.of(2026, 2, 16), 32_978, AmountCheck.MATCH),
            ),
            run("records.png"),
        )
    }

    @Test
    fun `an order detail image becomes exact rows`() {
        val date = LocalDate.of(2026, 3, 15)
        assertEquals(
            listOf(
                Expected("AAAA", TradeType.BUY, "3", "3.9999995", 1_200, "", date, 1_200, AmountCheck.MATCH),
                Expected("BBBB", TradeType.BUY, "0.15", "40", 600, "", date, 600, AmountCheck.MATCH),
            ),
            run("order-plan.png"),
        )
    }
}
