package app.tally.core.backup

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.core.recurring.Frequency
import kotlinx.serialization.Serializable

/*
 * 整库备份文件的内容（格式第 5 版：第 2 版多了分类预算和周期账，第 3 版多了商户设置和待确认的账，第 4 版账目和待确认的账多了来源，第 5 版分类多了图标）。字段名就是文件里的键名：改名等于换格式，要升 formatVersion
 * 并保证老版本文件（见测试里的 v1 样例）还能读。金额都是整数“分”，汇率是“乘以 1,000,000 后的整数”。
 * 不含应用锁（`lock.*`）和自动记账开关（`auto.*`）的设置：那是这台手机自己的。也不含没认出的通知原文。文件是明文 JSON，没有加密。
 */

/** 一个分类，id 和数据库里的一样。 */
@Serializable
data class BackupCategory(
    val id: Long,
    val parentId: Long?,
    val type: EntryType,
    val name: String,
    val sortOrder: Int,
    val hidden: Boolean,
    /** 第 5 版起才有；更早的文件读出来是空的，恢复时按名字配默认图标。 */
    val icon: String = "",
)

@Serializable
data class BackupTag(val id: Long, val name: String)

/** 一笔账，原样照抄数据库这一行（含当时定下的汇率和人民币金额）。 */
@Serializable
data class BackupEntry(
    val id: Long,
    val type: EntryType,
    val cnyCents: Long,
    val currency: Currency,
    val originalCents: Long,
    val rateMicros: Long,
    val categoryId: Long,
    val occurredAt: Long,
    val note: String,
    val createdAt: Long,
    /** 第 4 版起才有；null 表示不是通知记的。 */
    val source: EntrySource? = null,
)

/** 某笔账打了某个标签。 */
@Serializable
data class BackupEntryTag(val entryId: Long, val tagId: Long)

/** 某个支出一级分类的每月预算（整数分）。总预算在设置项 [BackupSnapshot.BUDGET_TOTAL_KEY] 里。 */
@Serializable
data class BackupCategoryBudget(val categoryId: Long, val cents: Long)

/** 一条周期账，数据库这一行的全部列。以 Day 结尾的是从 1970-01-01 起的天数。 */
@Serializable
data class BackupRecurringRule(
    val id: Long,
    val type: EntryType,
    val categoryId: Long,
    val currency: Currency,
    val originalCents: Long,
    val note: String,
    val frequency: Frequency,
    val startDay: Long,
    val handledThroughDay: Long?,
    val lastGeneratedDay: Long?,
    val paused: Boolean,
    val createdAt: Long,
)

/** 记住的商户设置，数据库这一行的全部列。 */
@Serializable
data class BackupMerchantRule(val merchant: String, val type: EntryType, val categoryId: Long, val trusted: Boolean)

/** 一笔待确认的账，数据库这一行的全部列。identity 是通知身份（摘要，没有通知原文）。 */
@Serializable
data class BackupPendingPayment(
    val id: Long,
    val identity: String,
    val type: EntryType,
    val cents: Long,
    val merchant: String,
    val occurredAt: Long,
    val createdAt: Long,
    /** 第 4 版起才有；null 表示不是通知记的。 */
    val source: EntrySource? = null,
)

@Serializable
data class BackupSnapshot(
    val magic: String = MAGIC,
    val formatVersion: Int = FORMAT_VERSION,
    /** 备份的时间（毫秒）。 */
    val createdAt: Long,
    val categories: List<BackupCategory>,
    val tags: List<BackupTag>,
    val entries: List<BackupEntry>,
    val entryTags: List<BackupEntryTag>,
    /** 键值设置（汇率、上次用的分类等），不含 `lock.*`。 */
    val settings: Map<String, String>,
    /** 第 2 版起才有；第 1 版文件读出来是空的。 */
    val categoryBudgets: List<BackupCategoryBudget> = emptyList(),
    /** 第 2 版起才有；第 1 版文件读出来是空的。 */
    val recurringRules: List<BackupRecurringRule> = emptyList(),
    /** 第 3 版起才有；更早的文件读出来是空的。 */
    val merchantRules: List<BackupMerchantRule> = emptyList(),
    /** 第 3 版起才有；更早的文件读出来是空的。 */
    val pendingPayments: List<BackupPendingPayment> = emptyList(),
) {
    companion object {
        const val MAGIC = "tally-backup"
        const val FORMAT_VERSION = 5

        /** 每月总预算的设置键，值是整数“分”的十进制文本。 */
        const val BUDGET_TOTAL_KEY = "budget.total"
    }
}
