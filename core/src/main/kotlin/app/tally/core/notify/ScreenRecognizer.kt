package app.tally.core.notify

import app.tally.core.entry.EntryType
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

/** 读到的一屏认出来是什么。 */
sealed interface ScreenRecognition {
    /** 不是付款页面：看过即丢。 */
    data object Discard : ScreenRecognition

    /** 单笔账单详情页。金额是人民币分，[paidAt] 是付款时间（毫秒时间戳）。 */
    data class BillDetail(val type: EntryType, val cents: Long, val merchant: String, val paidAt: Long) : ScreenRecognition

    /** 付款成功页。页面上看不出商户时 [merchant] 为空。 */
    data class PaymentSuccess(val type: EntryType, val cents: Long, val merchant: String) : ScreenRecognition

    /** 付款成功页但认不出；[text] 只有成功字样和带金额的行，页面其他文字不带出来。 */
    data class Unrecognized(val text: String) : ScreenRecognition
}

/** 认付款页面：输入是屏幕上从上到下的文字，只认账单详情页和付款成功页。 */
object ScreenRecognizer {
    /** 只读这些应用的页面。 */
    val packages: Set<String> = setOf(
        NotificationRules.WECHAT,
        NotificationRules.ALIPAY,
        "com.taobao.taobao",
        "com.jingdong.app.mall",
        "com.sankuai.meituan",
        "com.sankuai.meituan.takeoutnew",
        "com.xunmeng.pinduoduo",
        "com.ss.android.ugc.aweme",
        "com.unionpay",
        "com.vivo.wallet",
    )

    private const val NUMBER = """[0-9][0-9,]*\.[0-9]{2}"""
    private val SIGNED_AMOUNT = Regex("""([+-])($NUMBER)""")
    private val PAID_AMOUNT = Regex("""(?:[¥￥]\s*)?($NUMBER)""")
    private val BARE_AMOUNT = Regex("""[+-]?\s*$NUMBER""")
    private val NUMBER_ONLY = Regex("""(?:[¥￥]\s*)?[+-]?[0-9][0-9,]*(?:\.[0-9]+)?""")
    private val CURRENCY_ONLY = setOf("¥", "￥")

    private const val DONE = "交易成功"
    private val NOT_MERCHANTS = setOf("账单详情", DONE)
    private val SUCCESS_WORDS = setOf("支付成功", "付款成功")
    private val CHAT_CONTROLS = setOf("发送", "按住 说话", "按住说话", "切换到按住说话", "微信转账", "聊天信息", "表情")
    private const val CHAT_CONTROL_PREFIX = "更多功能按钮"
    private const val MAX_STORED_LINE = 20
    private const val MAX_SUCCESS_PAGE_LINES = 30
    private const val BALANCE = "余额"

    private const val TIME_LABEL = "支付时间"
    private val TIME_IN_LABEL = Regex("""$TIME_LABEL\s*[:：]?\s*(.*)""")
    private val TIME_SHAPE = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}""")
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)

    fun recognize(packageName: String, nodes: List<String>, zone: ZoneId): ScreenRecognition {
        if (packageName !in packages) return ScreenRecognition.Discard
        val page = nodes.map { it.trim() }.filter { it.isNotEmpty() }
        return billDetail(page, zone) ?: successPage(page)
    }

    private fun billDetail(page: List<String>, zone: ZoneId): ScreenRecognition.BillDetail? {
        if (DONE !in page) return null
        val at = page.indices.singleOrNull { SIGNED_AMOUNT.matches(page[it]) } ?: return null
        val merchant = page.getOrNull(at - 1) ?: return null
        if (merchant in NOT_MERCHANTS || NUMBER_ONLY.matches(merchant)) return null
        val (sign, number) = SIGNED_AMOUNT.matchEntire(page[at])!!.destructured
        val cents = PaymentRecognizer.parseCents(number) ?: return null
        val paidAt = paidAt(page, zone) ?: return null
        val type = if (sign == "-") EntryType.EXPENSE else EntryType.INCOME
        return ScreenRecognition.BillDetail(type, cents, merchant, paidAt)
    }

    /** 标签和时间在同一段文字里，或者时间是标签的下一段。 */
    private fun paidAt(page: List<String>, zone: ZoneId): Long? {
        val label = page.indexOfFirst { it.startsWith(TIME_LABEL) }
        if (label < 0) return null
        val inLabel = TIME_IN_LABEL.matchEntire(page[label])?.groupValues?.get(1).orEmpty()
        val written = inLabel.ifEmpty { page.getOrNull(label + 1).orEmpty() }
        if (!TIME_SHAPE.matches(written)) return null
        return try {
            LocalDateTime.parse(written, TIME_FORMAT).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun successPage(page: List<String>): ScreenRecognition {
        val success = page.indexOfFirst { it in SUCCESS_WORDS }
        if (success < 0 || page.any(::isChatControl)) return ScreenRecognition.Discard
        if (page.sumOf { node -> node.lines().count { it.isNotBlank() } } > MAX_SUCCESS_PAGE_LINES) {
            return ScreenRecognition.Discard
        }
        val amounts = page.indices.filter { mentionsAmount(page[it]) || isSplitAmount(page, it) }
        if (amounts.isEmpty()) return ScreenRecognition.Discard
        val at = amounts.singleOrNull()?.takeUnless { isBalance(page, it) }
        val cents = at?.let { PAID_AMOUNT.matchEntire(page[it]) }?.let { PaymentRecognizer.parseCents(it.groupValues[1]) }
        if (cents == null) return ScreenRecognition.Unrecognized(evidence(page))
        // 商户只认成功字样和金额之间唯一的那一行
        val between = if (at > success) page.subList(success + 1, at).filter { it !in CURRENCY_ONLY } else emptyList()
        val merchant = between.singleOrNull()?.takeUnless { '\n' in it || BALANCE in it }.orEmpty()
        return ScreenRecognition.PaymentSuccess(EntryType.EXPENSE, cents, merchant)
    }

    private fun isChatControl(text: String): Boolean = text in CHAT_CONTROLS || text.startsWith(CHAT_CONTROL_PREFIX)

    /** 货币符号单独一段、数字在下一段：整数或一位小数这样的写法，单看数字认不出是金额。 */
    private fun isSplitAmount(page: List<String>, index: Int): Boolean =
        page.getOrNull(index - 1) in CURRENCY_ONLY && NUMBER_ONLY.matches(page[index])

    private fun mentionsAmount(text: String): Boolean =
        NotificationRules.amountMention.containsMatchIn(text) || BARE_AMOUNT.matches(text)

    /** 写着“余额”，或者紧跟在一个只写了“余额”名目的标签后面。 */
    private fun isBalance(page: List<String>, index: Int): Boolean {
        if (BALANCE in page[index]) return true
        // 中间单独的货币符号跳过
        val label = page.subList(0, index).lastOrNull { it !in CURRENCY_ONLY } ?: return false
        return BALANCE in label && label.none { it.isDigit() }
    }

    /** 认不出时留下的文字：成功字样和带金额的短行，余额和长句子不留。 */
    private fun evidence(page: List<String>): String = page.indices
        .filterNot { isBalance(page, it) }
        .flatMap { index ->
            val split = isSplitAmount(page, index)
            page[index].lines().map { it.trim() }.filter {
                it in SUCCESS_WORDS || (split || mentionsAmount(it)) && BALANCE !in it && it.length <= MAX_STORED_LINE
            }
        }
        .joinToString("\n")
}
