package app.tally.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** 一笔账打了哪个标签。删账或删标签时，这条标记跟着删，另一边不受影响。 */
@Entity(
    tableName = "entry_tag",
    primaryKeys = ["entryId", "tagId"],
    foreignKeys = [
        ForeignKey(entity = EntryEntity::class, parentColumns = ["id"], childColumns = ["entryId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tagId")],
)
data class EntryTagCrossRef(
    val entryId: Long,
    val tagId: Long,
)
