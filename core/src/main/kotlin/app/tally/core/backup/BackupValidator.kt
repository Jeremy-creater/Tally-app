package app.tally.core.backup

import app.tally.core.category.CategoryIcons
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.RateParser
import app.tally.core.money.RateTable
import app.tally.core.recurring.RecurringDates

/** 哪一种行。 */
enum class RowKind { CATEGORY, TAG, ENTRY, RULE, PENDING }

/** 备份内容哪里前后对不上。带的 id 是出问题的那一行。 */
sealed interface BackupIssue {
    /** id 不是正数（数据库不会产生这样的 id）。 */
    data class InvalidId(val kind: RowKind, val id: Long) : BackupIssue
    data class DuplicateId(val kind: RowKind, val id: Long) : BackupIssue

    /** 二级分类的上级不存在。 */
    data class DanglingParent(val categoryId: Long) : BackupIssue

    /** 分类超过两级（上级本身也是二级分类，或者上级是自己）。 */
    data class NestedTooDeep(val categoryId: Long) : BackupIssue

    /** 二级分类和上级一个是支出一个是收入。 */
    data class TypeMismatch(val categoryId: Long) : BackupIssue
    data class DuplicateTagName(val name: String) : BackupIssue

    /** 分类图标超过 [app.tally.core.category.CategoryIcons.MAX_LENGTH] 个字符。 */
    data class IconTooLong(val categoryId: Long) : BackupIssue

    /** 账指向的分类不存在。 */
    data class DanglingCategory(val entryId: Long) : BackupIssue

    /** 账是支出却记在收入分类里（或反过来）。 */
    data class EntryTypeMismatch(val entryId: Long) : BackupIssue

    /** 金额或汇率不在允许范围内。 */
    data class InvalidAmount(val entryId: Long) : BackupIssue

    /** 人民币金额不等于 原币 × 汇率，或者人民币账的汇率不是 1。 */
    data class InconsistentAmount(val entryId: Long) : BackupIssue

    /** 标签标记指向的账不存在。 */
    data class DanglingEntry(val entryId: Long) : BackupIssue

    /** 标签标记指向的标签不存在。 */
    data class DanglingTag(val tagId: Long) : BackupIssue
    data class DuplicateEntryTag(val entryId: Long, val tagId: Long) : BackupIssue

    /** 周期账指向的分类不存在。 */
    data class DanglingRuleCategory(val ruleId: Long) : BackupIssue

    /** 周期账是支出却挂在收入分类上（或反过来）。 */
    data class RuleTypeMismatch(val ruleId: Long) : BackupIssue

    /** 周期账金额不在允许范围内。 */
    data class InvalidRuleAmount(val ruleId: Long) : BackupIssue

    /** 周期账的某个日期不在 1900～2200 年之间。 */
    data class InvalidRuleDate(val ruleId: Long) : BackupIssue

    /** 预算指向的分类不存在。 */
    data class DanglingBudgetCategory(val categoryId: Long) : BackupIssue

    /** 预算只能设在支出一级分类上。 */
    data class BudgetNotTopExpense(val categoryId: Long) : BackupIssue
    data class DuplicateBudget(val categoryId: Long) : BackupIssue
    data class InvalidBudgetAmount(val categoryId: Long) : BackupIssue

    /** 总预算设置项不是允许范围内的整数“分”。 */
    data class InvalidTotalBudget(val value: String) : BackupIssue

    /** 商户设置指向的分类不存在。 */
    data class DanglingMerchantCategory(val merchant: String) : BackupIssue

    /** 商户设置的类型和分类的类型不一样。 */
    data class MerchantTypeMismatch(val merchant: String) : BackupIssue

    /** 只有支出商户能被信任。 */
    data class TrustedIncomeMerchant(val merchant: String) : BackupIssue
    data class BlankMerchant(val categoryId: Long) : BackupIssue
    data class DuplicateMerchantRule(val merchant: String, val type: EntryType) : BackupIssue
    data class BlankPendingIdentity(val pendingId: Long) : BackupIssue
    data class DuplicatePendingIdentity(val pendingId: Long) : BackupIssue
    data class InvalidPendingAmount(val pendingId: Long) : BackupIssue
    data class InvalidPendingTime(val pendingId: Long) : BackupIssue
}

sealed interface BackupValidation {
    data object Ok : BackupValidation
    data class Invalid(val issue: BackupIssue) : BackupValidation
}

/**
 * 恢复前检查备份内容：通过的备份能原样写进数据库而不违反任何约束。
 * 从不抛异常（越界的金额先拦下，不交给会抛异常的 [FxConverter]）。只报第一个问题。
 */
object BackupValidator {
    fun validate(snapshot: BackupSnapshot): BackupValidation {
        val issue = ids(snapshot) ?: categories(snapshot) ?: tags(snapshot) ?: entries(snapshot) ?: entryTags(snapshot)
            ?: rules(snapshot) ?: budgets(snapshot) ?: totalBudget(snapshot)
            ?: merchantRules(snapshot) ?: pendingPayments(snapshot)
        return if (issue == null) BackupValidation.Ok else BackupValidation.Invalid(issue)
    }

    private fun ids(s: BackupSnapshot): BackupIssue? {
        val all = listOf(
            RowKind.CATEGORY to s.categories.map { it.id },
            RowKind.TAG to s.tags.map { it.id },
            RowKind.ENTRY to s.entries.map { it.id },
            RowKind.RULE to s.recurringRules.map { it.id },
            RowKind.PENDING to s.pendingPayments.map { it.id },
        )
        for ((kind, ids) in all) ids.firstOrNull { it <= 0 }?.let { return BackupIssue.InvalidId(kind, it) }
        for ((kind, ids) in all) firstDuplicate(ids)?.let { return BackupIssue.DuplicateId(kind, it) }
        return null
    }

    private fun categories(s: BackupSnapshot): BackupIssue? {
        val byId = s.categories.associateBy { it.id }
        // 只限长度：别的版本写的、不在这一版可选范围里的图标照样能恢复。
        s.categories.firstOrNull { it.icon.length > CategoryIcons.MAX_LENGTH }?.let { return BackupIssue.IconTooLong(it.id) }
        for (c in s.categories) {
            val parentId = c.parentId ?: continue
            val parent = byId[parentId] ?: return BackupIssue.DanglingParent(c.id)
            if (parent.parentId != null || parent.id == c.id) return BackupIssue.NestedTooDeep(c.id)
            if (parent.type != c.type) return BackupIssue.TypeMismatch(c.id)
        }
        return null
    }

    private fun tags(s: BackupSnapshot): BackupIssue? =
        firstDuplicate(s.tags.map { it.name })?.let { BackupIssue.DuplicateTagName(it) }

    private fun entries(s: BackupSnapshot): BackupIssue? {
        val cats = s.categories.associateBy { it.id }
        for (e in s.entries) {
            val cat = cats[e.categoryId] ?: return BackupIssue.DanglingCategory(e.id)
            if (cat.type != e.type) return BackupIssue.EntryTypeMismatch(e.id)
            amountIssue(e)?.let { return it }
        }
        return null
    }

    private fun amountIssue(e: BackupEntry): BackupIssue? {
        val inRange = e.cnyCents > 0 && e.originalCents in 1..AmountParser.MAX_CENTS && e.rateMicros in 1..RateParser.MAX_MICROS
        if (!inRange) return BackupIssue.InvalidAmount(e.id)
        val cnyRateOk = e.currency != Currency.CNY || e.rateMicros == RateTable.CNY_MICROS
        if (!cnyRateOk || e.cnyCents != FxConverter.toCnyCents(e.originalCents, e.rateMicros)) return BackupIssue.InconsistentAmount(e.id)
        return null
    }

    private fun entryTags(s: BackupSnapshot): BackupIssue? {
        val entryIds = s.entries.mapTo(HashSet()) { it.id }
        val tagIds = s.tags.mapTo(HashSet()) { it.id }
        val seen = HashSet<BackupEntryTag>()
        for (p in s.entryTags) {
            if (p.entryId !in entryIds) return BackupIssue.DanglingEntry(p.entryId)
            if (p.tagId !in tagIds) return BackupIssue.DanglingTag(p.tagId)
            if (!seen.add(p)) return BackupIssue.DuplicateEntryTag(p.entryId, p.tagId)
        }
        return null
    }

    private fun rules(s: BackupSnapshot): BackupIssue? {
        val cats = s.categories.associateBy { it.id }
        for (r in s.recurringRules) {
            val cat = cats[r.categoryId] ?: return BackupIssue.DanglingRuleCategory(r.id)
            if (cat.type != r.type) return BackupIssue.RuleTypeMismatch(r.id)
            if (r.originalCents !in 1..AmountParser.MAX_CENTS) return BackupIssue.InvalidRuleAmount(r.id)
            val days = listOfNotNull(r.startDay, r.handledThroughDay, r.lastGeneratedDay)
            if (days.any { it !in RULE_DAYS }) return BackupIssue.InvalidRuleDate(r.id)
        }
        return null
    }

    private fun budgets(s: BackupSnapshot): BackupIssue? {
        val cats = s.categories.associateBy { it.id }
        val seen = HashSet<Long>()
        for (b in s.categoryBudgets) {
            val cat = cats[b.categoryId] ?: return BackupIssue.DanglingBudgetCategory(b.categoryId)
            if (cat.parentId != null || cat.type != EntryType.EXPENSE) return BackupIssue.BudgetNotTopExpense(b.categoryId)
            if (!seen.add(b.categoryId)) return BackupIssue.DuplicateBudget(b.categoryId)
            if (b.cents !in 1..AmountParser.MAX_CENTS) return BackupIssue.InvalidBudgetAmount(b.categoryId)
        }
        return null
    }

    /** 只认 App 自己写得出来的样子：不带符号、空格、前导零的半角数字。 */
    private fun totalBudget(s: BackupSnapshot): BackupIssue? {
        val value = s.settings[BackupSnapshot.BUDGET_TOTAL_KEY] ?: return null
        val cents = value.takeIf { PLAIN_POSITIVE.matches(it) }?.toLongOrNull()
        return if (cents != null && cents <= AmountParser.MAX_CENTS) null else BackupIssue.InvalidTotalBudget(value)
    }

    private fun merchantRules(s: BackupSnapshot): BackupIssue? {
        val cats = s.categories.associateBy { it.id }
        val seen = HashSet<Pair<String, EntryType>>()
        for (r in s.merchantRules) {
            if (r.merchant.isBlank()) return BackupIssue.BlankMerchant(r.categoryId)
            val cat = cats[r.categoryId] ?: return BackupIssue.DanglingMerchantCategory(r.merchant)
            if (cat.type != r.type) return BackupIssue.MerchantTypeMismatch(r.merchant)
            if (r.trusted && r.type != EntryType.EXPENSE) return BackupIssue.TrustedIncomeMerchant(r.merchant)
            if (!seen.add(r.merchant to r.type)) return BackupIssue.DuplicateMerchantRule(r.merchant, r.type)
        }
        return null
    }

    /** 待确认的账不挂分类；时间只要求不是负数（通知自带的时间原样存着）。 */
    private fun pendingPayments(s: BackupSnapshot): BackupIssue? {
        val identities = HashSet<String>()
        for (p in s.pendingPayments) {
            if (p.identity.isBlank()) return BackupIssue.BlankPendingIdentity(p.id)
            if (!identities.add(p.identity)) return BackupIssue.DuplicatePendingIdentity(p.id)
            if (p.cents !in 1..AmountParser.MAX_CENTS) return BackupIssue.InvalidPendingAmount(p.id)
            if (p.occurredAt < 0 || p.createdAt < 0) return BackupIssue.InvalidPendingTime(p.id)
        }
        return null
    }

    private val RULE_DAYS = RecurringDates.MIN.toEpochDay()..RecurringDates.MAX.toEpochDay()

    private val PLAIN_POSITIVE = Regex("[1-9][0-9]*")

    private fun <T> firstDuplicate(items: List<T>): T? {
        val seen = HashSet<T>()
        return items.firstOrNull { !seen.add(it) }
    }
}
