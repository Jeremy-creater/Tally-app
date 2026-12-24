package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import app.tally.core.entry.EntryType
import app.tally.data.entity.CategoryEntity

@Dao
interface CategoryDao {
    @Insert
    suspend fun insert(category: CategoryEntity): Long

    @Update
    suspend fun update(category: CategoryEntity)

    @Delete
    suspend fun delete(category: CategoryEntity)

    @Query("SELECT * FROM category ORDER BY id")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE id = :id")
    suspend fun getById(id: Long): CategoryEntity?

    @Query("SELECT COUNT(*) FROM category")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM recurring_rule WHERE categoryId = :categoryId")
    suspend fun countRecurringRules(categoryId: Long): Int

    @Query("SELECT * FROM category WHERE parentId IS NULL AND type = :type ORDER BY sortOrder, id")
    suspend fun parents(type: EntryType): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE parentId = :parentId ORDER BY sortOrder, id")
    suspend fun children(parentId: Long): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE name = :name ORDER BY id")
    suspend fun findByName(name: String): List<CategoryEntity>
}
