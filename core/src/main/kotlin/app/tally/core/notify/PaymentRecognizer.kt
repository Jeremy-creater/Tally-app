package app.tally.core.notify

import app.tally.core.entry.EntryType
import app.tally.core.money.AmountParser
import app.tally.core.money.MoneyResult

/** 一条通知认出来是什么。 */
sealed interface Recognition {
    /** 不是支付类通知（或者没有金额）：看过即丢，哪里都不存。 */
    data object Discard : Recognition

    /** 认出的付款（EXPENSE）或收款（INCOME），金额是人民币分；通知里没写商户时 [merchant] 为空。 */
    data class Payment(val type: EntryType, val cents: Long, val merchant: String) : Recognition

    /** 支付类通知、带金额，但认不出。 */
    data object Unrecognized : Recognition
}

object PaymentRecognizer {
    private val COUNT_PREFIX = Regex("""^\[[0-9]+条\]\s*""")

    /** 超过这个长度的数字串肯定超过单笔上限，不必再拿去匹配。 */
    private const val MAX_AMOUNT_LENGTH = 20
    private val GROUPED = Regex("""[1-9][0-9]{0,2}(?:,[0-9]{3})+(?:\.[0-9]+)?""")

    /** 这个应用的通知值不值得打开看。别的应用的一律不读内容。 */
    fun isPaymentSource(packageName: String): Boolean = packageName in NotificationRules.titles

    fun recognize(packageName: String, title: String, text: String): Recognition {
        if (title !in NotificationRules.titles[packageName].orEmpty()) return Recognition.Discard
        val body = stripPrefixes(title, text)
        if (!NotificationRules.amountMention.containsMatchIn(body)) return Recognition.Discard
        return NotificationRules.rules
            .filter { it.packageName == packageName }
            .firstNotNullOfOrNull { match(it, body) }
            ?: Recognition.Unrecognized
    }

    /** 去掉开头的 `[N条]` 和“标题: ”（只认和标题一样的发送人），剩下的才是通知内容。 */
    internal fun stripPrefixes(title: String, text: String): String {
        var rest = text
        while (true) {
            val count = COUNT_PREFIX.find(rest)
            rest = when {
                count != null -> rest.substring(count.value.length)
                title.isNotEmpty() && (rest.startsWith("$title:") || rest.startsWith("$title：")) ->
                    rest.substring(title.length + 1).trimStart()
                else -> return rest
            }
        }
    }

    private fun match(rule: PaymentRule, body: String): Recognition.Payment? {
        val groups = rule.pattern.matchEntire(body)?.groupValues?.drop(1) ?: return null
        val merchant = if (groups.size > 1) groups.first() else ""
        // 商户位置上还带金额，说明一段话里有几个金额，不能猜是哪一个
        if (NotificationRules.amountMention.containsMatchIn(merchant)) return null
        val cents = parseCents(groups.last()) ?: return null
        return Recognition.Payment(rule.type, cents, merchant)
    }

    /** 带千分位时分组必须正确（`12,34.00` 不算数）；金额范围沿用手动记账的规则。 */
    internal fun parseCents(written: String): Long? {
        if (written.length > MAX_AMOUNT_LENGTH) return null
        if (',' in written && !GROUPED.matches(written)) return null
        return (AmountParser.parseYuanToCents(written.replace(",", "")) as? MoneyResult.Ok)?.value
    }
}
