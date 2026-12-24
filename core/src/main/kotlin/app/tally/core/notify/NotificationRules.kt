package app.tally.core.notify

import app.tally.core.entry.EntryType

/** 一条识别规则：整段正文要和 [pattern] 完全一致。有两个分组时依次是商户、金额，只有一个时是金额。 */
internal class PaymentRule(val packageName: String, val type: EntryType, val pattern: Regex)

/**
 * 认哪些通知、怎么认，都在这张表里；通知的实际写法还没在手机上核对过，认不出时往这里加。
 * 正则要在电脑和安卓上都能编译：安卓要求单独出现的 `]`、`}` 也转义。
 */
internal object NotificationRules {
    const val WECHAT = "com.tencent.mm"
    const val ALIPAY = "com.eg.android.AlipayGphone"

    /** 只有这些应用里、标题一字不差的通知才算支付类通知。 */
    val titles: Map<String, Set<String>> = mapOf(
        WECHAT to setOf("微信支付", "微信收款助手"),
        ALIPAY to setOf("支付宝", "支付宝通知", "交易提醒"),
    )

    private const val AMOUNT = """([0-9][0-9,]*(?:\.[0-9]+)?)"""
    private const val MERCHANT = """([^¥￥\r\n]+?)"""
    private const val YEN = """[¥￥]"""

    // 只容忍这两种尾巴；别的多余文字一律当认不出，免得把营销消息记成账。
    private const val POINTS_TAIL = """(?:，点击领取[0-9]+个支付宝积分。)?"""
    private const val VISIT_TAIL = """(?:\(朋友到店\))?"""

    private fun expense(packageName: String, pattern: String) = PaymentRule(packageName, EntryType.EXPENSE, Regex(pattern))
    private fun income(packageName: String, pattern: String) = PaymentRule(packageName, EntryType.INCOME, Regex(pattern))

    val rules: List<PaymentRule> = listOf(
        expense(WECHAT, "已支付$YEN$AMOUNT"),
        expense(WECHAT, "向${MERCHANT}付款$YEN$AMOUNT"),
        expense(ALIPAY, "你有一笔${AMOUNT}元的支出$POINTS_TAIL"),
        expense(ALIPAY, "你向${MERCHANT}付款${AMOUNT}元$POINTS_TAIL"),
        income(WECHAT, "微信支付收款${AMOUNT}元$VISIT_TAIL"),
        income(WECHAT, "收款到账$YEN$AMOUNT$VISIT_TAIL"),
        income(ALIPAY, "支付宝成功收款${AMOUNT}元"),
        income(ALIPAY, "你有一笔${AMOUNT}元的收入"),
    )

    private const val CODES = "USDT|USDC|USD|HKD|EUR|GBP|JPY|CNY|RMB"
    private const val SYMBOLS = """[¥￥$€£₩]"""
    private const val UNITS = "万?元|美元|美金|港元|港币|日元|欧元|英镑|澳元|台币|韩元|泰铢"

    /** “带金额”：货币记号（含外币）紧挨着一个数字。单纯的个数（1个积分）不算。 */
    val amountMention = Regex(
        """(?:$SYMBOLS|$CODES)\s*[-−]?\s*\p{Nd}|\p{Nd}\s*(?:$UNITS|$SYMBOLS|$CODES)""",
    )
}
