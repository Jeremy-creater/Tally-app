package app.tally.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 支付类通知、带金额但认不出的原文，用来补充识别规则。source 是来源应用的包名。 */
@Entity(tableName = "unrecognized_notification")
data class UnrecognizedNotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String,
    val title: String,
    val text: String,
    val postedAt: Long,
)
