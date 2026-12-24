package app.tally.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency

/**
 * 一条周期账。金额是原币种的整数“分”；以 Day 结尾的列是日期（从 1970-01-01 起的天数）。
 * handledThroughDay：这天及以前到期的都处理过了；lastGeneratedDay：最近一次真正记账的到期日。
 * 被周期账用着的分类不能删（RESTRICT）。
 */
@Entity(
    tableName = "recurring_rule",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("categoryId")],
)
data class RecurringRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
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
