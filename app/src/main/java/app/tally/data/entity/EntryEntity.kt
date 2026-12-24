package app.tally.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource

/**
 * 一笔账。金额都是整数“分”，汇率是“乘以 1,000,000 后的整数”。
 * 人民币账：originalCents == cnyCents，rateMicros == 1_000_000。
 * 被账目用着的分类不能删（RESTRICT），所以账目永远指向一个存在的分类。
 */
@Entity(
    tableName = "entry",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("occurredAt"), Index("categoryId")],
)
data class EntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: EntryType,
    val cnyCents: Long,
    val currency: Currency,
    val originalCents: Long,
    val rateMicros: Long,
    val categoryId: Long,
    val occurredAt: Long,
    val note: String,
    val createdAt: Long,
    /** 从哪个应用的通知记下的；手动记的、周期账生成的、0.4.0 之前的是 null。 */
    val source: EntrySource? = null,
)
