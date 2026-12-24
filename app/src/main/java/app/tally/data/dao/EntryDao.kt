package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import app.tally.data.entity.EntryEntity

@Dao
interface EntryDao {
    @Insert
    suspend fun insert(entry: EntryEntity): Long

    @Update
    suspend fun update(entry: EntryEntity)

    @Delete
    suspend fun delete(entry: EntryEntity)

    @Query("DELETE FROM entry WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    /** 发生时间在 [fromInclusive, toExclusive) 内的账，按时间、id 排。 */
    @Query("SELECT * FROM entry WHERE occurredAt >= :fromInclusive AND occurredAt < :toExclusive ORDER BY occurredAt, id")
    suspend fun between(fromInclusive: Long, toExclusive: Long): List<EntryEntity>

    @Query("SELECT * FROM entry WHERE id = :id")
    suspend fun getById(id: Long): EntryEntity?

    @Query("SELECT * FROM entry ORDER BY id")
    suspend fun getAll(): List<EntryEntity>

    @Query("SELECT COUNT(*) FROM entry")
    suspend fun count(): Int

    /** 直接记在这个分类上的账有几笔（不含它的二级分类）。 */
    @Query("SELECT COUNT(*) FROM entry WHERE categoryId = :categoryId")
    suspend fun countInCategory(categoryId: Long): Int
}
