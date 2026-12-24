package app.tally.core.invest.scan

import app.tally.core.ocr.TextLine

/** 五类版式的文字框。位置照真实页面的排法，内容全是编的。 */
internal object ScanFixtures {
    fun box(left: Int, top: Int, right: Int, bottom: Int, text: String) = TextLine(text, left, top, right, bottom, 0.99f)

    /** 一行左右两个框：标签在左，值靠右。 */
    private fun pair(top: Int, label: String, value: String) =
        listOf(box(34, top, 250, top + 46, label), box(700, top + 2, 1045, top + 46, value))

    /** (a) 定投订单详情：一页两个币。 */
    fun order(extra: List<TextLine> = emptyList()): List<TextLine> = listOf(
        box(60, 30, 160, 70, "08:08"),
        box(51, 100, 224, 150, "订单详情"),
        box(51, 206, 165, 252, "订单号"), box(816, 205, 1111, 249, "No.20260318"),
        box(52, 300, 198, 346, "订单时间"), box(930, 302, 1126, 343, "2026/03/15"),
        box(51, 383, 200, 428, "定投名称"), box(976, 382, 1129, 427, "示例组合"),
        box(50, 466, 201, 511, "投资期数"), box(969, 464, 1127, 512, "第7期"),
        box(49, 708, 133, 761, "币种"), box(478, 710, 680, 758, "金额 (USDT)"),
        box(132, 794, 219, 837, "AAAA"), box(475, 791, 531, 836, "12"),
        box(52, 887, 253, 936, "价格 (USDT)"), box(478, 889, 730, 934, "到账数量 (AAAA)"),
        box(52, 971, 256, 1011, "3.99999950"), box(478, 971, 683, 1011, "3.00000000"),
        box(49, 1108, 133, 1161, "币种"), box(478, 1109, 680, 1160, "金额(USDT)"),
        box(131, 1191, 211, 1236, "BBBB"), box(477, 1194, 509, 1233, "6"),
        box(51, 1287, 253, 1335, "价格 (USDT)"), box(477, 1289, 721, 1333, "到账数量 (BBBB)"),
        box(54, 1372, 339, 1409, "40.00000000"), box(479, 1371, 683, 1411, "0.15000000"),
    ) + extra

    val completion: List<TextLine> = listOf(
        box(66, 560, 182, 620, "释放"), box(542, 562, 934, 618, "2026/03/18 02:10:40"),
        box(66, 626, 182, 686, "完成"), box(540, 628, 936, 684, "2026/03/18 02:11:05"),
    )

    /** (b) 定投计划详情。 */
    fun plan(status: String = "成功", fee: String = "O USDT"): List<TextLine> = listOf(
        box(118, 73, 269, 121, "BBBB"),
        *pair(176, "计划名称", "CCCC/BBBB定投计划").toTypedArray(),
        *pair(266, "每期定投金额", "6 USDT").toTypedArray(),
        *pair(355, "购买数量", "0.15000000 BBBB").toTypedArray(),
        *pair(445, "当前价格", "1 USDT ≈ 0.03 BBBB").toTypedArray(),
        *pair(533, "状态", status).toTypedArray(),
        *pair(623, "付款账户", "现货账户").toTypedArray(),
        *pair(806, "交易手续费", fee).toTypedArray(),
        *pair(897, "价差金额", "0.00020000 BBBB").toTypedArray(),
        *pair(1076, "交易日期", "2026-03-12 21:07").toTypedArray(),
    )

    /** (c) Alpha 详情。 */
    fun alpha(
        headerCoin: String = "+0.076923 CCCC",
        headerCash: String = "-10 USDT",
        kind: String = "即时/买入",
        estimate: String = "+0.07692307 CCCC",
        fee: String = "$0",
        updated: String = "2026-03-10 17:41:02",
    ): List<TextLine> = listOf(
        box(480, 35, 601, 104, "详情"),
        box(151, 220, 917, 300, headerCoin),
        box(448, 329, 622, 379, headerCash),
        box(38, 627, 176, 684, "订单ID"), box(478, 630, 1024, 683, "26031000000000000000"),
        *pair(736, "类型", kind).toTypedArray(),
        *pair(1059, "预计收款金额", estimate).toTypedArray(),
        *pair(1166, "最低收款金额", "+0.076500 CCCC").toTypedArray(),
        *pair(1270, "均价", "130.00000650 USDT").toTypedArray(),
        *pair(1748, "网络费用", "$0 (参考价格)").toTypedArray(),
        *pair(1857, "交易手续费", fee).toTypedArray(),
        *pair(1966, "创建时间", "2026-03-10 17:40:50").toTypedArray(),
        *pair(2074, "更新时间", updated).toTypedArray(),
    )

    private fun listRecord(y: Int, head: List<TextLine>, price: String, amount: String, qty: String, fee: String) =
        head + listOf(
            box(43, y + 77, 138, y + 133, "价格"), box(378, y + 75, 498, y + 128, price),
            box(582, y + 77, 680, y + 133, "金额"), box(863, y + 76, 1040, y + 131, amount),
            box(41, y + 143, 138, y + 199, "数量"), box(413, y + 141, 501, y + 196, qty),
            box(582, y + 143, 677, y + 199, "费用"), box(907, y + 142, 1010, y + 197, fee),
        )

    private fun listHead(y: Int, side: String, date: String) =
        listOf(box(39, y, 153, y + 60, side), box(184, y + 2, 473, y + 56, date))

    /** (d) 交易记录列表：标题就是标的名。 */
    val records: List<TextLine> =
        listOf(
            box(431, 14, 649, 82, "示例科技"), box(785, 30, 1056, 111, "更多建仓"),
            box(405, 81, 678, 129, "现价2.345 0.50%"),
            box(43, 184, 260, 246, "交易记录"), box(864, 186, 997, 242, "看行情"),
        ) +
            listRecord(319, listHead(319, "买入", "2026-03-09"), "2.500", "750.00", "300", "0.20") +
            listRecord(590, listOf(box(41, 590, 473, 650, "买入2026-03-02")), "2.400", "1,200.00", "500", "0.21>") +
            listRecord(863, listHead(863, "卖出", "2026-02-16"), "3.000", "330.00", "110", "0.22")

    private fun fill(y: Int, name: String, side: String, price: String, amount: String, qty: String, time: String) = listOf(
        box(42, y, 572, y + 58, name), box(839, y, 1038, y + 58, side),
        box(42, y + 118, 218, y + 172, "成交价格"), box(361, y + 120, 523, y + 171, price),
        box(555, y + 120, 735, y + 172, "成交金额"), box(884, y + 118, 1040, y + 173, amount),
        box(42, y + 217, 217, y + 269, "成交数量"), box(424, y + 214, 526, y + 273, qty),
        box(555, y + 217, 733, y + 269, "成交时间"), box(839, y + 216, 1039, y + 271, time),
    )

    private fun dateHeader(y: Int, date: String) = box(42, y, 261, y + 42, date)

    /** (e) 成交列表：按日期分组。 */
    val fills: List<TextLine> =
        listOf(dateHeader(69, "2026-04-07")) +
            fill(190, "示例ETF159000", "证券买入", "2.5000", "750.00", "300", "10:11:12") +
            dateHeader(692, "2026-03-03") +
            fill(810, "沪深300ETF159001", "证券卖出", "2.4000", "960.00", "400", "13:02:33")

    /** 同一天两笔（中间没有日期头），另一天一笔。 */
    val groupedFills: List<TextLine> =
        listOf(dateHeader(69, "2026-04-07")) +
            fill(190, "示例ETF159000", "证券买入", "2.5000", "750.00", "300", "10:11:12") +
            fill(560, "沪深300ETF159001", "证券买入", "2.6000", "520.00", "200", "10:20:00") +
            dateHeader(1060, "2026-03-03") +
            fill(1180, "沪深300ETF159001", "证券卖出", "2.4000", "960.00", "400", "13:02:33")

    val chat: List<TextLine> = listOf(
        box(500, 40, 640, 90, "示例群聊"), box(60, 200, 500, 250, "明天 10:30 见，带 300 块"),
        box(60, 300, 500, 350, "2026-03-03"), box(60, 400, 300, 450, "价格"), box(400, 400, 500, 450, "2.5"),
    )
}
