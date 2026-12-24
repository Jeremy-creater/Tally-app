package app.tally.core.notify

import app.tally.core.entry.EntryType

/** 测试矩阵里的样例通知，全部是假数据。 */
object NotifySamples {
    const val W = "com.tencent.mm"
    const val A = "com.eg.android.AlipayGphone"

    data class Sample(val id: String, val pkg: String, val title: String, val text: String, val expected: Recognition)

    private fun e(cents: Long, merchant: String = "") = Recognition.Payment(EntryType.EXPENSE, cents, merchant)
    private fun i(cents: Long, merchant: String = "") = Recognition.Payment(EntryType.INCOME, cents, merchant)
    private val u = Recognition.Unrecognized
    private val d = Recognition.Discard

    val all: List<Sample> = listOf(
        Sample("s01", W, "微信支付", "已支付¥12.50", e(1250)),
        Sample("s02", W, "微信支付", "[3条]微信支付: 已支付¥12.50", e(1250)),
        Sample("s03", W, "微信支付", "向星星便利店付款¥8.00", e(800, "星星便利店")),
        Sample("s04", W, "微信支付", "向测试面馆付款￥1,234.56", e(123456, "测试面馆")),
        Sample("s05", W, "微信支付", "向7天便利店付款¥8.00", e(800, "7天便利店")),
        Sample("s06", A, "交易提醒", "你有一笔23.00元的支出，点击领取1个支付宝积分。", e(2300)),
        Sample("s07", A, "支付宝", "你向虚构超市付款45.60元", e(4560, "虚构超市")),
        Sample("s08", A, "支付宝通知", "你向虚构书店付款9.9元", e(990, "虚构书店")),
        Sample("s09", A, "交易提醒", "你有一笔10,000,000.00元的支出", e(1_000_000_000)),
        Sample("s10", W, "微信支付", "微信支付收款0.01元", i(1)),
        Sample("s11", W, "微信收款助手", "[2条]微信收款助手: 微信支付收款88.00元(朋友到店)", i(8800)),
        Sample("s12", W, "微信支付", "收款到账¥66.00", i(6600)),
        Sample("s13", A, "支付宝", "支付宝成功收款15.80元", i(1580)),
        Sample("s14", A, "交易提醒", "你有一笔100元的收入", i(10000)),
        Sample("m01", W, "微信支付", "送你一张¥5.00优惠券，点击领取", u),
        Sample("m02", A, "支付宝", "红包到账提醒：最高领88.00元，限今天", u),
        Sample("m03", A, "支付宝通知", "你向虚构超市付款满20元立减5元", u),
        Sample("m04", W, "微信支付", "已支付¥12.50，恭喜获得抽奖机会", u),
        Sample("m05", W, "微信支付", "支付有礼，快来看看", d),
        Sample("b01", A, "支付宝", "余额宝收益到账0.52元", u),
        Sample("b02", A, "交易提醒", "花呗账单提醒：本月应还300.00元", u),
        Sample("b03", W, "微信支付", "信用卡还款提醒：本期账单¥1,200.00", u),
        Sample("b04", W, "微信支付", "零钱余额¥356.20", u),
        Sample("b05", A, "交易提醒", "退款到账12.50元", u),
        Sample("b06", W, "微信支付", "支付失败，¥12.50未扣款", u),
        Sample("b07", W, "微信支付", "待支付¥12.50，请尽快完成", u),
        Sample("c01", W, "张三", "我已支付¥20.00", d),
        Sample("c02", W, "测试家庭群", "李四: 微信支付收款50.00元", d),
        Sample("c03", W, "微信支付交流群", "已支付¥9.00", d),
        Sample("c04", W, "微信支付 ", "已支付¥9.00", d),
        Sample("c05", W, "交易提醒", "你有一笔23.00元的支出", d),
        Sample("c06", A, "微信支付", "已支付¥12.50", d),
        Sample("c07", "com.example.chat", "微信支付", "已支付¥12.50", d),
        Sample("c08", W, "微信支付", "张三: 已支付¥12.50", u),
        Sample("c09", W, "微信支付", "我昨天已支付¥20.00，记得还我", u),
        Sample("x01", W, "微信支付", "已支付¥0.00", u),
        Sample("x02", W, "微信支付", "已支付¥12.345", u),
        Sample("x03", W, "微信支付", "已支付¥10,000,000.01", u),
        Sample("x04", W, "微信支付", "已支付¥12,34.00", u),
        Sample("x05", W, "微信支付", "已支付¥1,2345.00", u),
        Sample("x06", W, "微信支付", "已支付¥1,234,56", u),
        Sample("x07", W, "微信支付", "已支付¥-5.00", u),
        Sample("x08", W, "微信支付", "已支付US$12.00", u),
        Sample("x09", W, "微信支付", "已支付HK$30.00", u),
        Sample("x10", A, "支付宝", "你向虚构超市付款12.00美元", u),
        Sample("x11", W, "微信支付", "已支付¥10.00，优惠¥2.00", u),
        Sample("x12", W, "微信支付", "微信支付凭证", d),
        Sample("x13", W, "微信支付", "", d),
    )
}
