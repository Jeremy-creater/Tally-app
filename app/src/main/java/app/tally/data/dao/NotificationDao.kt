package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import app.tally.core.entry.EntryType
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.entity.SeenNotificationEntity
import app.tally.data.entity.UnrecognizedNotificationEntity

/** 自动记账的四张表。 */
@Dao
interface NotificationDao {
    /** 待确认，最近的付款在前。 */
    @Query("SELECT * FROM pending_payment ORDER BY occurredAt DESC, id DESC")
    suspend fun pending(): List<PendingPaymentEntity>

    @Query("SELECT * FROM merchant_rule ORDER BY merchant, type")
    suspend fun merchantRules(): List<MerchantRuleEntity>

    @Query("SELECT * FROM seen_notification ORDER BY identity")
    suspend fun seenAll(): List<SeenNotificationEntity>

    /** 没认出的通知，最近的在前。 */
    @Query("SELECT * FROM unrecognized_notification ORDER BY postedAt DESC, id DESC")
    suspend fun unrecognized(): List<UnrecognizedNotificationEntity>

    /** 记下通知身份；已经记过时什么都不做，返回 -1。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSeenIfNew(row: SeenNotificationEntity): Long

    @Upsert
    suspend fun putSeen(row: SeenNotificationEntity)

    /** 哪些账是通知记进去的。 */
    @Query("SELECT entryId FROM seen_notification WHERE entryId IS NOT NULL")
    suspend fun notificationEntryIds(): List<Long>

    @Insert
    suspend fun insertPending(row: PendingPaymentEntity): Long

    /** 给还在待确认、没有商户名的那一笔补上商户；返回改了几行。 */
    @Query("UPDATE pending_payment SET merchant = :merchant WHERE identity = :identity AND merchant = ''")
    suspend fun fillPendingMerchant(identity: String, merchant: String): Int

    @Query("SELECT * FROM pending_payment WHERE id = :id")
    suspend fun pendingById(id: Long): PendingPaymentEntity?

    @Query("SELECT COUNT(*) FROM pending_payment")
    suspend fun pendingCount(): Int

    @Query("DELETE FROM pending_payment WHERE id = :id")
    suspend fun deletePending(id: Long): Int

    @Query("SELECT * FROM merchant_rule WHERE merchant = :merchant AND type = :type")
    suspend fun merchantRule(merchant: String, type: EntryType): MerchantRuleEntity?

    @Upsert
    suspend fun putMerchantRule(row: MerchantRuleEntity)

    /** 取消信任，记住的分类保留。 */
    @Query("UPDATE merchant_rule SET trusted = 0 WHERE merchant = :merchant AND type = :type")
    suspend fun untrust(merchant: String, type: EntryType)

    @Query("UPDATE merchant_rule SET categoryId = :categoryId WHERE merchant = :merchant AND type = :type")
    suspend fun setMerchantCategory(merchant: String, type: EntryType, categoryId: Long)

    @Insert
    suspend fun insertUnrecognized(row: UnrecognizedNotificationEntity)

    /** 只留时间最新的 [keep] 条。 */
    @Query(
        "DELETE FROM unrecognized_notification WHERE id NOT IN " +
            "(SELECT id FROM unrecognized_notification ORDER BY postedAt DESC, id DESC LIMIT :keep)",
    )
    suspend fun trimUnrecognized(keep: Int)

    @Query("DELETE FROM unrecognized_notification WHERE id = :id")
    suspend fun deleteUnrecognized(id: Long)
}
