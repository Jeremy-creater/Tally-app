package app.tally.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 键值设置（汇率、上次用的分类、应用锁等），值统一存文本。 */
@Entity(tableName = "setting")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)
