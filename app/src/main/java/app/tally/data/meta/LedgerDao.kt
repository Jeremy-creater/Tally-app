package app.tally.data.meta

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface LedgerDao {
    @Query("SELECT * FROM ledger ORDER BY sortOrder, id")
    suspend fun all(): List<LedgerEntity>

    @Insert
    suspend fun insert(row: LedgerEntity): Long

    @Query("UPDATE ledger SET name = :name WHERE id = :id")
    suspend fun setName(id: Long, name: String): Int

    @Query("UPDATE ledger SET color = :colorKey WHERE id = :id")
    suspend fun setColor(id: Long, colorKey: String): Int

    @Query("UPDATE ledger SET icon = :iconKey WHERE id = :id")
    suspend fun setIcon(id: Long, iconKey: String): Int

    @Query("UPDATE ledger SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun setSortOrder(id: Long, sortOrder: Int)

    @Query("UPDATE ledger SET deleting = 1 WHERE id = :id")
    suspend fun markDeleting(id: Long)

    /** 暂存的行转正，放到第 [sortOrder] 位。 */
    @Query("UPDATE ledger SET deleting = 0, sortOrder = :sortOrder WHERE id = :id")
    suspend fun activate(id: Long, sortOrder: Int): Int

    @Query("DELETE FROM ledger WHERE id = :id")
    suspend fun delete(id: Long)
}
