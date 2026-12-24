package app.tally.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.tally.core.entry.EntryType
import app.tally.core.notify.EntrySource

/** 从通知里认出、等用户确认的一笔（人民币分）。identity 是通知身份，同一条通知只会有一行。 */
@Entity(tableName = "pending_payment", indices = [Index(value = ["identity"], unique = true)])
data class PendingPaymentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val identity: String,
    val type: EntryType,
    val cents: Long,
    val merchant: String,
    val occurredAt: Long,
    val createdAt: Long,
    /** 从哪个应用的通知记下的；手动记的、周期账生成的、0.4.0 之前的是 null。 */
    val source: EntrySource? = null,
)
