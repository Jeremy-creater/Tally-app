package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.tally.data.entity.CategoryBudgetEntity

@Dao
interface BudgetDao {
    @Query("SELECT * FROM category_budget ORDER BY categoryId")
    suspend fun getAll(): List<CategoryBudgetEntity>

    @Upsert
    suspend fun put(row: CategoryBudgetEntity)

    @Query("DELETE FROM category_budget WHERE categoryId = :categoryId")
    suspend fun delete(categoryId: Long)
}
