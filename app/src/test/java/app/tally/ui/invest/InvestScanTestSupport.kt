package app.tally.ui.invest

import android.graphics.Bitmap
import android.os.Looper
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.core.invest.scan.ScanDefaults
import app.tally.core.ocr.OcrImage
import app.tally.core.ocr.TextLine
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.at
import app.tally.data.invest.okId
import app.tally.data.invest.rawRows
import app.tally.data.invest.savedId
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

/** 假识别用的文字框（版式照 core 里的样例，内容全是编的）。 */
object FakePages {
    private fun box(left: Int, top: Int, right: Int, bottom: Int, text: String) = TextLine(text, left, top, right, bottom, 0.99f)

    data class Fill(
        val name: String,
        val side: String,
        val price: String,
        val amount: String,
        val qty: String,
        val time: String,
        val date: String,
    )

    val buyEtf = Fill("示例ETF159000", "证券买入", "2.5000", "750.00", "300", "10:11:12", "2026-04-07")
    val sellOther = Fill("沪深300ETF159001", "证券卖出", "2.4000", "960.00", "400", "13:02:33", "2026-03-03")

    /** 成交列表：每笔前面带自己的日期头。 */
    fun fills(vararg rows: Fill): List<TextLine> = rows.flatMapIndexed { i, f ->
        val y = 190 + i * 620
        listOf(
            box(42, y - 121, 261, y - 79, f.date),
            box(42, y, 572, y + 58, f.name), box(839, y, 1038, y + 58, f.side),
            box(42, y + 118, 218, y + 172, "成交价格"), box(361, y + 120, 523, y + 171, f.price),
            box(555, y + 120, 735, y + 172, "成交金额"), box(884, y + 118, 1040, y + 173, f.amount),
            box(42, y + 217, 217, y + 269, "成交数量"), box(424, y + 214, 526, y + 273, f.qty),
            box(555, y + 217, 733, y + 269, "成交时间"), box(839, y + 216, 1039, y + 271, f.time),
        )
    }

    data class Record(val date: String, val price: String, val amount: String, val qty: String, val fee: String, val side: String = "买入")

    /** 交易记录列表：标题就是标的名，只有日期。 */
    fun records(title: String, vararg rows: Record): List<TextLine> = listOf(
        box(431, 14, 649, 82, title), box(785, 30, 1056, 111, "更多建仓"),
        box(405, 81, 678, 129, "现价2.345 0.50%"),
        box(43, 184, 260, 246, "交易记录"), box(864, 186, 997, 242, "看行情"),
    ) + rows.flatMapIndexed { i, r ->
        val y = 319 + i * 271
        listOf(
            box(39, y, 153, y + 60, r.side), box(184, y + 2, 473, y + 56, r.date),
            box(43, y + 77, 138, y + 133, "价格"), box(378, y + 75, 498, y + 128, r.price),
            box(582, y + 77, 680, y + 133, "金额"), box(863, y + 76, 1040, y + 131, r.amount),
            box(41, y + 143, 138, y + 199, "数量"), box(413, y + 141, 501, y + 196, r.qty),
            box(582, y + 143, 677, y + 199, "费用"), box(907, y + 142, 1010, y + 197, r.fee),
        )
    }

    private fun pair(top: Int, label: String, value: String) =
        listOf(box(34, top, 250, top + 46, label), box(700, top + 2, 1045, top + 46, value))

    /** 定投计划详情：价格是 金额 ÷ 数量 算的（6 ÷ 0.15 = 40）。 */
    val plan: List<TextLine> = listOf(box(118, 73, 269, 121, "BBBB")) +
        pair(176, "计划名称", "CCCC/BBBB定投计划") + pair(266, "每期定投金额", "6 USDT") +
        pair(355, "购买数量", "0.15000000 BBBB") + pair(445, "当前价格", "1 USDT ≈ 0.03 BBBB") +
        pair(533, "状态", "成功") + pair(623, "付款账户", "现货账户") + pair(806, "交易手续费", "0 USDT") +
        pair(897, "价差金额", "0.00020000 BBBB") + pair(1076, "交易日期", "2026-03-12 21:07")
}

/**
 * 假的识别引擎：每张假图片用不同的宽度区分，认出固定的框；[failing] 里的图识别时出错。
 */
class FakeScan(private vararg val pages: List<TextLine>) {
    val failing = mutableSetOf<Int>()
    val images: List<ScanImage> = pages.indices.map { i -> ScanImage { Bitmap.createBitmap(1100 + i, 2400, Bitmap.Config.ARGB_8888) } }
    var closed = 0
        private set

    val engine: ScanEngine = {
        object : ScanRecognizer {
            override fun recognize(image: OcrImage): List<TextLine> {
                val index = image.width - 1100
                check(index !in failing) { "fake engine failure" }
                return pages[index]
            }

            override fun close() {
                closed++
            }
        }
    }
}

/** 内存账本加假数据。时钟固定在 2026-12-11 10:00（上海）。 */
class ScanLedger {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    val now = at("2026-12-11 10:00")
    val db: TallyDatabase = inMemoryDb()
    val repo = InvestRepository(db, { now }, Dispatchers.Default)

    fun portfolio(name: String = "组合A", currency: InvestCurrency = InvestCurrency.CNY): Long =
        runBlocking { okId(repo.createPortfolio(name, currency)) }

    /** 给组合设图片识别默认值：手续费 0.20、时间 10:10。 */
    fun withDefaults(portfolioId: Long): Long = portfolioId.also {
        runBlocking { repo.setScanDefaults(it, ScanDefaults(20, LocalTime.of(10, 10))) }
    }

    fun security(portfolioId: Long, name: String = "示例ETF", code: String = "159000"): Long =
        runBlocking { okId(repo.createSecurity(portfolioId, name, code)) }

    fun trade(securityId: Long, type: TradeType, qty: String, price: String, time: String, gross: String = ""): Long =
        runBlocking { savedId(repo.saveTrade(TradeDraft(type, securityId, qty, price, "", at(time), gross = gross))) }

    /** securityId|type|occurredAt|qtyE8|priceE8|fee|gross。 */
    fun trades(): List<String> =
        db.rawRows("SELECT securityId, type, occurredAt, qtyE8, priceE8, fee, gross FROM invest_trade ORDER BY id")

    fun tradeCount(): Int = trades().size

    fun close() = db.close()
}

/** 推主线程直到 [condition] 成立（后台做完要回主线程）。 */
fun awaitMain(what: String, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 10_000
    while (!condition()) {
        check(System.currentTimeMillis() < deadline) { "timed out: $what" }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        Thread.sleep(10)
    }
}
