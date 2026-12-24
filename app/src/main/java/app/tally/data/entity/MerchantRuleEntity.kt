package app.tally.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import app.tally.core.entry.EntryType

/** 记住的商户设置：这个商户的这类账上次选的分类、是否信任。删分类时跟着删。 */
@Entity(
    tableName = "merchant_rule",
    primaryKeys = ["merchant", "type"],
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("categoryId")],
)
data class MerchantRuleEntity(
    val merchant: String,
    val type: EntryType,
    val categoryId: Long,
    val trusted: Boolean,
)
