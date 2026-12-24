package app.tally.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import app.tally.data.entity.EntryTagCrossRef
import app.tally.data.entity.TagEntity

/** 一个标签用在几笔账上。 */
data class TagUse(val tagId: Long, val uses: Int)

@Dao
interface TagDao {
    @Insert
    suspend fun insert(tag: TagEntity): Long

    @Query("SELECT * FROM tag WHERE name = :name")
    suspend fun findByName(name: String): TagEntity?

    @Query("SELECT * FROM tag ORDER BY name")
    suspend fun getAll(): List<TagEntity>

    @Query("SELECT COUNT(*) FROM tag")
    suspend fun count(): Int

    @Query("SELECT * FROM tag WHERE id = :id")
    suspend fun getById(id: Long): TagEntity?

    @Query("UPDATE tag SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    /** 删标签；它在账上的标记（entry_tag）由外键连带删掉，账本身不动。 */
    @Query("DELETE FROM tag WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Insert
    suspend fun insertEntryTag(ref: EntryTagCrossRef)

    @Query("SELECT tag.* FROM tag JOIN entry_tag ON entry_tag.tagId = tag.id WHERE entry_tag.entryId = :entryId ORDER BY tag.name")
    suspend fun tagsOf(entryId: Long): List<TagEntity>

    @Query("DELETE FROM entry_tag WHERE entryId = :entryId")
    suspend fun clearEntryTags(entryId: Long)

    @Query("SELECT tagId, COUNT(*) AS uses FROM entry_tag GROUP BY tagId")
    suspend fun uses(): List<TagUse>

    @Query("SELECT COUNT(*) FROM entry_tag")
    suspend fun entryTagCount(): Int
}
