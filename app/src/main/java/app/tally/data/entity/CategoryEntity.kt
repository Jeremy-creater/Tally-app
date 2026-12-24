package app.tally.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.tally.core.entry.EntryType

/**
 * 分类。parentId 为空是一级分类，否则是它下面的二级分类。
 * 删一级分类会连带删它的二级分类；但只要其中任何一个被账目用着，整次删除都会被数据库拒绝。
 */
@Entity(
    tableName = "category",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("parentId")],
)
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val parentId: Long?,
    val type: EntryType,
    val name: String,
    val sortOrder: Int,
    val hidden: Boolean = false,
    /** 表情图标（第 5 版加的列）。 */
    @ColumnInfo(defaultValue = "''") val icon: String = "",
)
