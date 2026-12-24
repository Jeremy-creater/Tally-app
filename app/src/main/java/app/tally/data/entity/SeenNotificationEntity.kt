package app.tally.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 处理过的通知身份（只有摘要，没有原文），系统再送来时不再处理。
 * entryId 是这条通知记成的账；那笔账之后可能被删掉，所以不设外键。
 */
@Entity(tableName = "seen_notification")
data class SeenNotificationEntity(
    @PrimaryKey val identity: String,
    val seenAt: Long,
    val entryId: Long?,
)
