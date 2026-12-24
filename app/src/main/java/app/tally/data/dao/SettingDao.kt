package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.tally.data.entity.SettingEntity

@Dao
interface SettingDao {
    @Upsert
    suspend fun putRow(row: SettingEntity)

    suspend fun put(key: String, value: String) = putRow(SettingEntity(key, value))

    @Query("SELECT value FROM setting WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Query("SELECT * FROM setting ORDER BY `key`")
    suspend fun all(): List<SettingEntity>

    @Query("DELETE FROM setting WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("SELECT COUNT(*) FROM setting WHERE `key` = :key")
    suspend fun countKey(key: String): Int
}
