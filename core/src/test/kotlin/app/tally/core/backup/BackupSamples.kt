package app.tally.core.backup

import app.tally.core.entry.EntryType
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.RateParser
import app.tally.core.money.RateTable
import app.tally.core.notify.EntrySource
import app.tally.core.recurring.Frequency
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull
import io.kotest.property.RandomSource

private fun <T> Arb<T>.draw(rs: RandomSource): T = sample(rs).value

/** 测试用的备份样例（假数据）和随机备份生成器。 */
object BackupSamples {
    /** 2026-12-05 20:15 上海时间。 */
    const val DEC_5_2015: Long = 1_796_472_900_000

    /** 和 `backup/v1-sample.json` 一一对应的内容。 */
    val golden = BackupSnapshot(
        magic = "tally-backup",
        formatVersion = 1,
        createdAt = 1_796_097_600_000,
        categories = listOf(
            BackupCategory(1, null, EntryType.EXPENSE, "餐饮", 0, false),
            BackupCategory(2, 1, EntryType.EXPENSE, "三餐", 0, false),
            BackupCategory(3, null, EntryType.EXPENSE, "购物", 1, false),
            BackupCategory(4, 3, EntryType.EXPENSE, "数码电器", 0, false),
            BackupCategory(5, null, EntryType.EXPENSE, "娱乐", 2, true),
            BackupCategory(6, null, EntryType.INCOME, "工资", 0, false),
        ),
        tags = listOf(BackupTag(1, "旅行"), BackupTag(2, "日本")),
        entries = listOf(
            BackupEntry(1, EntryType.EXPENSE, 7480, Currency.USD, 1050, 7_123_400, 4, DEC_5_2015, "Apple, \"Store\"", DEC_5_2015),
            BackupEntry(2, EntryType.EXPENSE, 3000, Currency.CNY, 3000, 1_000_000, 2, 1_796_081_400_000, "", 1_796_081_400_000),
        ),
        entryTags = listOf(BackupEntryTag(1, 1)),
        settings = mapOf("rate.USD" to "7123400", "lastCategory.EXPENSE" to "4"),
    )

    /** 和 `backup/v2-sample.json` 一一对应的内容。 */
    val goldenV2 = BackupSnapshot(
        magic = "tally-backup",
        formatVersion = 2,
        createdAt = 1_796_702_400_000,
        categories = listOf(
            BackupCategory(1, null, EntryType.EXPENSE, "餐饮", 0, false),
            BackupCategory(2, 1, EntryType.EXPENSE, "三餐", 0, false),
            BackupCategory(3, null, EntryType.EXPENSE, "通讯订阅", 1, false),
            BackupCategory(4, 3, EntryType.EXPENSE, "会员订阅", 0, false),
            BackupCategory(5, null, EntryType.INCOME, "工资", 0, false),
        ),
        tags = emptyList(),
        entries = listOf(
            BackupEntry(1, EntryType.EXPENSE, 3000, Currency.CNY, 3000, 1_000_000, 2, 1_796_472_900_000, "", 1_796_472_900_000),
        ),
        entryTags = emptyList(),
        settings = mapOf("rate.USD" to "7123400", "budget.total" to "500000"),
        categoryBudgets = listOf(BackupCategoryBudget(1, 150_000)),
        recurringRules = listOf(
            BackupRecurringRule(7, EntryType.EXPENSE, 4, Currency.USD, 999, "假订阅", Frequency.MONTHLY, 20_742, 20_773, 20_742, true, 1_795_000_000_000),
        ),
    )

    /** 和 `backup/v3-sample.json` 一一对应的内容（假数据）。 */
    val goldenV3 = goldenV2.copy(
        formatVersion = 3,
        merchantRules = listOf(
            BackupMerchantRule("虚构超市", EntryType.EXPENSE, 2, true),
            BackupMerchantRule("虚构公司", EntryType.INCOME, 5, false),
        ),
        pendingPayments = listOf(
            BackupPendingPayment(4, "ab12cd34", EntryType.EXPENSE, 800, "星星便利店", 1_796_700_000_000, 1_796_700_060_000),
        ),
    )

    /** 和 `backup/v4-sample.json` 一一对应的内容（假数据）。 */
    val goldenV4 = goldenV3.copy(
        formatVersion = 4,
        entries = listOf(
            goldenV3.entries.single().copy(source = EntrySource.WECHAT),
            BackupEntry(2, EntryType.EXPENSE, 800, Currency.CNY, 800, 1_000_000, 2, 1_796_473_000_000, "虚构超市", 1_796_473_000_000, EntrySource.ALIPAY),
            BackupEntry(3, EntryType.INCOME, 500, Currency.CNY, 500, 1_000_000, 5, 1_796_474_000_000, "手动", 1_796_474_000_000, null),
        ),
        pendingPayments = listOf(
            goldenV3.pendingPayments.single().copy(source = EntrySource.WECHAT),
            BackupPendingPayment(5, "ef56ab78", EntryType.INCOME, 1200, "", 1_796_700_100_000, 1_796_700_160_000, EntrySource.ALIPAY),
            BackupPendingPayment(6, "09cd12ef", EntryType.EXPENSE, 99, "虚构书店", 1_796_700_200_000, 1_796_700_260_000, null),
        ),
    )

    fun goldenV4Text(): String =
        requireNotNull(javaClass.getResource("/backup/v4-sample.json")) { "golden v4 file missing" }.readText(Charsets.UTF_8)

    fun goldenV3Text(): String =
        requireNotNull(javaClass.getResource("/backup/v3-sample.json")) { "golden v3 file missing" }.readText(Charsets.UTF_8)

    fun goldenV2Text(): String =
        requireNotNull(javaClass.getResource("/backup/v2-sample.json")) { "golden v2 file missing" }.readText(Charsets.UTF_8)

    fun goldenText(): String =
        requireNotNull(javaClass.getResource("/backup/v1-sample.json")) { "golden file missing" }.readText(Charsets.UTF_8)

    /** 备注、名字里专挑难编码的字符：控制字符、U+2028/2029、表情、引号、反斜杠、中文。 */
    private val pieces = listOf("a", "中", "\u0000", "\u0001", "\n", "\r", "\t", " ", " ", "😀", "👨‍👩‍👧", "\"", "\\", "/", " ", "{", "}", ",", "'")
    val text: Arb<String> = Arb.list(Arb.element(pieces), 0..12).map { it.joinToString("") }

    private val sources: List<EntrySource?> = listOf(null) + EntrySource.entries

    private val id: Arb<Long> = Arb.long(1L..Long.MAX_VALUE)

    /** 任意内容（不保证前后一致）的备份；[amounts] 决定金额和汇率的取值范围。头部固定是合法的 v1。 */
    fun snapshots(amounts: Arb<Long> = Arb.long(1L..AmountParser.MAX_CENTS)): Arb<BackupSnapshot> {
        val category = Arb.bind(id, id.orNull(0.3), Arb.enum<EntryType>(), text, Arb.int(), Arb.boolean()) { i, p, t, n, o, h ->
            BackupCategory(i, p, t, n, o, h)
        }
        val tag = Arb.bind(id, text) { i, n -> BackupTag(i, n) }
        val entry = arbitrary { rs ->
            val r = rs.random
            BackupEntry(
                id = id.draw(rs),
                type = EntryType.entries.random(r),
                cnyCents = amounts.draw(rs),
                currency = Currency.entries.random(r),
                originalCents = amounts.draw(rs),
                rateMicros = amounts.draw(rs),
                categoryId = id.draw(rs),
                occurredAt = r.nextLong(),
                note = text.draw(rs),
                createdAt = r.nextLong(),
            )
        }
        val pair = Arb.bind(id, id) { e, t -> BackupEntryTag(e, t) }
        val budget = Arb.bind(id, amounts) { c, cents -> BackupCategoryBudget(c, cents) }
        val rule = arbitrary { rs ->
            val r = rs.random
            BackupRecurringRule(
                id = id.draw(rs),
                type = EntryType.entries.random(r),
                categoryId = id.draw(rs),
                currency = Currency.entries.random(r),
                originalCents = amounts.draw(rs),
                note = text.draw(rs),
                frequency = Frequency.entries.random(r),
                startDay = r.nextLong(),
                handledThroughDay = if (r.nextBoolean()) r.nextLong() else null,
                lastGeneratedDay = if (r.nextBoolean()) r.nextLong() else null,
                paused = r.nextBoolean(),
                createdAt = r.nextLong(),
            )
        }
        val body = Arb.bind(
            Arb.long(),
            Arb.list(category, 0..6),
            Arb.list(tag, 0..4),
            Arb.list(entry, 0..6),
            Arb.list(pair, 0..4),
            Arb.list(Arb.bind(text, text) { k, v -> k to v }, 0..4),
        ) { created, cats, tags, entries, pairs, settings ->
            BackupSnapshot(createdAt = created, categories = cats, tags = tags, entries = entries, entryTags = pairs, settings = settings.toMap())
        }
        return Arb.bind(body, Arb.list(budget, 0..4), Arb.list(rule, 0..5)) { s, budgets, rules ->
            s.copy(categoryBudgets = budgets, recurringRules = rules)
        }
    }

    /**
     * 前后一致的备份（正常 App 数据库导出的样子）：分类最多两级、子分类类型跟上级、
     * 每笔账指向存在且同类型的分类、金额 = 原币 × 汇率、id 和标签名都不重复、id 可以很大。
     */
    val validSnapshots: Arb<BackupSnapshot> = arbitrary { rs ->
        val r = rs.random
        var next = r.nextLong(1, 1_000_000_000_000)
        fun newId(): Long { next += r.nextLong(1, 1000); return next }

        val categories = mutableListOf<BackupCategory>()
        for (type in EntryType.entries) {
            repeat(r.nextInt(0, 4)) { pi ->
                val parent = BackupCategory(newId(), null, type, "p$pi${text.draw(rs)}", pi, r.nextBoolean())
                categories += parent
                repeat(r.nextInt(0, 4)) { ci ->
                    categories += BackupCategory(newId(), parent.id, type, "c$ci", ci, r.nextBoolean())
                }
            }
        }
        val tags = List(r.nextInt(0, 5)) { BackupTag(newId(), "t$it${text.draw(rs)}") }
        val entries = if (categories.isEmpty()) {
            emptyList()
        } else {
            List(r.nextInt(0, 15)) {
                val cat = categories.random(r)
                val currency = Currency.entries.random(r)
                val orig = r.nextLong(1, AmountParser.MAX_CENTS + 1)
                val rate = if (currency == Currency.CNY) RateTable.CNY_MICROS else r.nextLong(1, RateParser.MAX_MICROS + 1)
                BackupEntry(
                    newId(), cat.type, FxConverter.toCnyCents(orig, rate), currency, orig, rate, cat.id, r.nextLong(), text.draw(rs), r.nextLong(),
                    sources.random(r),
                )
            }
        }
        val pairs = if (entries.isEmpty() || tags.isEmpty()) {
            emptyList()
        } else {
            List(r.nextInt(0, 10)) { BackupEntryTag(entries.random(r).id, tags.random(r).id) }.distinct()
        }
        val budgets = categories.filter { it.parentId == null && it.type == EntryType.EXPENSE }
            .filter { r.nextBoolean() }
            .map { BackupCategoryBudget(it.id, r.nextLong(1, AmountParser.MAX_CENTS + 1)) }
        val rules = if (categories.isEmpty()) {
            emptyList()
        } else {
            List(r.nextInt(0, 6)) {
                val cat = categories.random(r)
                BackupRecurringRule(
                    newId(), cat.type, cat.id, Currency.entries.random(r), r.nextLong(1, AmountParser.MAX_CENTS + 1), text.draw(rs),
                    Frequency.entries.random(r), r.nextLong(0, 40_000),
                    if (r.nextBoolean()) r.nextLong(0, 40_000) else null,
                    if (r.nextBoolean()) r.nextLong(0, 40_000) else null,
                    r.nextBoolean(), r.nextLong(),
                )
            }
        }
        val total = if (r.nextBoolean()) mapOf("budget.total" to r.nextLong(1, AmountParser.MAX_CENTS + 1).toString()) else emptyMap()

        val merchantRules = if (categories.isEmpty()) {
            emptyList()
        } else {
            List(r.nextInt(0, 6)) {
                val cat = categories.random(r)
                BackupMerchantRule("商户$it${text.draw(rs)}", cat.type, cat.id, cat.type == EntryType.EXPENSE && r.nextBoolean())
            }
        }
        val pending = List(r.nextInt(0, 6)) {
            BackupPendingPayment(
                newId(), "identity$it", EntryType.entries.random(r), r.nextLong(1, AmountParser.MAX_CENTS + 1),
                if (r.nextBoolean()) "" else "m${text.draw(rs)}", r.nextLong(0, Long.MAX_VALUE), r.nextLong(0, Long.MAX_VALUE),
                sources.random(r),
            )
        }

        BackupSnapshot(
            createdAt = r.nextLong(),
            categories = categories.shuffled(r),
            tags = tags,
            entries = entries,
            entryTags = pairs,
            settings = mapOf("rate.USD" to r.nextLong(1, RateParser.MAX_MICROS + 1).toString()) + total,
            categoryBudgets = budgets,
            recurringRules = rules,
            merchantRules = merchantRules,
            pendingPayments = pending,
        )
    }

    /** 前后一致的备份，再把账目金额、汇率换成任意整数（含 0、负数、Long 极值）。 */
    val validWithGarbageAmounts: Arb<BackupSnapshot> = arbitrary { rs ->
        val s = validSnapshots.draw(rs)
        val any = Arb.long()
        s.copy(entries = s.entries.map { it.copy(cnyCents = any.draw(rs), originalCents = any.draw(rs), rateMicros = any.draw(rs)) })
    }
}
