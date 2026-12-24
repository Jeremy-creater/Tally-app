package app.tally.data.meta

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 账本登记表的一行。id 自增且不复用（AUTOINCREMENT），删掉的 id 不会再发给新账本，
 * 这样 `ledger_<id>.db` 文件名永远不会指向别的账本留下的文件。
 * [type] 存 [app.tally.core.ledger.LedgerType.encode] 的文字；[colorKey]、[iconKey] 存调色板和图标的 key。
 * [deleting] 为 true 表示删除做到一半（文件可能还在），下次打开时要把删除做完，不当作正常账本显示。
 */
@Entity(tableName = "ledger")
data class LedgerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: String,
    @ColumnInfo(name = "color") val colorKey: String,
    @ColumnInfo(name = "icon") val iconKey: String,
    val sortOrder: Int,
    val deleting: Boolean = false,
)
