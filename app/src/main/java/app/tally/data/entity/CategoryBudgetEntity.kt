package app.tally.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/** 某个分类每月的预算（整数分），每个分类最多一条。删分类时预算跟着删。总预算在设置项里。 */
@Entity(
    tableName = "category_budget",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class CategoryBudgetEntity(
    @PrimaryKey val categoryId: Long,
    val cents: Long,
)
