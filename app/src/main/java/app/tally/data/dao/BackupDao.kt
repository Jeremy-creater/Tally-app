package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import app.tally.data.entity.CategoryBudgetEntity
import app.tally.data.entity.CategoryEntity
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.EntryTagCrossRef
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.entity.RecurringRuleEntity
import app.tally.data.entity.SettingEntity
import app.tally.data.entity.TagEntity

/** 整库备份、恢复和一键清空用的读写。只在 [app.tally.data.BackupRepository]、[app.tally.data.WipeRepository] 的事务里调用。 */
@Dao
interface BackupDao {
    @Query("SELECT * FROM tag ORDER BY id")
    suspend fun tags(): List<TagEntity>

    @Query("SELECT * FROM entry_tag ORDER BY entryId, tagId")
    suspend fun entryTags(): List<EntryTagCrossRef>

    /** 能带走的设置：除应用锁（`lock.*`）和自动记账开关（`auto.*`）以外的。 */
    @Query("SELECT * FROM setting WHERE substr(`key`, 1, 5) NOT IN ('lock.', 'auto.') ORDER BY `key`")
    suspend fun portableSettings(): List<SettingEntity>

    @Query("SELECT * FROM pending_payment ORDER BY id")
    suspend fun pendingPayments(): List<PendingPaymentEntity>

    @Query("DELETE FROM merchant_rule")
    suspend fun clearMerchantRules()

    @Query("DELETE FROM pending_payment")
    suspend fun clearPendingPayments()

    @Query("DELETE FROM unrecognized_notification")
    suspend fun clearUnrecognized()

    /** 处理过的通知身份照旧，只是不再指向某一笔账（账的 id 会被重新使用）。 */
    @Query("UPDATE seen_notification SET entryId = NULL")
    suspend fun unlinkSeenEntries()

    @Insert
    suspend fun insertMerchantRules(rows: List<MerchantRuleEntity>)

    @Insert
    suspend fun insertPendingPayments(rows: List<PendingPaymentEntity>)

    @Query("SELECT * FROM category_budget ORDER BY categoryId")
    suspend fun categoryBudgets(): List<CategoryBudgetEntity>

    @Query("SELECT * FROM recurring_rule ORDER BY id")
    suspend fun recurringRules(): List<RecurringRuleEntity>

    @Query("DELETE FROM category_budget")
    suspend fun clearCategoryBudgets()

    @Query("DELETE FROM recurring_rule")
    suspend fun clearRecurringRules()

    @Query("DELETE FROM entry_tag")
    suspend fun clearEntryTags()

    @Query("DELETE FROM entry")
    suspend fun clearEntries()

    @Query("DELETE FROM tag")
    suspend fun clearTags()

    @Query("DELETE FROM category")
    suspend fun clearCategories()

    @Query("DELETE FROM setting WHERE substr(`key`, 1, 5) NOT IN ('lock.', 'auto.')")
    suspend fun clearPortableSettings()

    @Insert
    suspend fun insertCategories(rows: List<CategoryEntity>)

    @Insert
    suspend fun insertTags(rows: List<TagEntity>)

    @Insert
    suspend fun insertEntries(rows: List<EntryEntity>)

    @Insert
    suspend fun insertEntryTags(rows: List<EntryTagCrossRef>)

    @Insert
    suspend fun insertCategoryBudgets(rows: List<CategoryBudgetEntity>)

    @Insert
    suspend fun insertRecurringRules(rows: List<RecurringRuleEntity>)

    @Insert
    suspend fun insertSettings(rows: List<SettingEntity>)
}
