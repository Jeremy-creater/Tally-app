package app.tally.data

import androidx.room.withTransaction
import app.tally.core.tag.TagName
import app.tally.core.tag.TagNameResult
import app.tally.core.tag.TagRenameResult
import app.tally.core.tag.TagRules
import app.tally.data.entity.TagEntity

/** 找到或新建标签的结果：标签 id，或者名字全是空白。 */
sealed interface TagIdResult {
    data class Ok(val id: Long) : TagIdResult
    data object Blank : TagIdResult
}

class TagRepository(private val db: TallyDatabase) {
    /** 先整理名字（去首尾空白、合并中间空白），有同名标签就用它，没有才新建。 */
    suspend fun getOrCreate(raw: String): TagIdResult {
        val name = when (val n = TagName.normalize(raw)) {
            is TagNameResult.Ok -> n.name
            TagNameResult.Blank -> return TagIdResult.Blank
        }
        return db.withTransaction {
            val dao = db.tagDao()
            TagIdResult.Ok(dao.findByName(name)?.id ?: dao.insert(TagEntity(name = name)))
        }
    }

    /** 新增标签（标签管理页用）：名字的整理和重名检查同改名，空白或重名时什么都不加。 */
    suspend fun add(raw: String): TagRenameResult = db.withTransaction {
        val dao = db.tagDao()
        // 新标签没有“现在的名字”，用空串：整理后的名字不会是空串
        val result = TagRules.validateRename("", raw, dao.getAll().map { it.name })
        if (result is TagRenameResult.Ok) dao.insert(TagEntity(name = result.name))
        result
    }

    /** 全部标签，按名字排。 */
    suspend fun all(): List<TagEntity> = db.tagDao().getAll()

    /** 每个用过的标签用在几笔账上；没用过的不在里面。 */
    suspend fun uses(): Map<Long, Int> = db.tagDao().uses().associate { it.tagId to it.uses }

    /** 改名：名字按 [TagRules] 整理和检查，重名或空白时什么都不改。 */
    suspend fun rename(id: Long, raw: String): TagRenameResult = db.withTransaction {
        val dao = db.tagDao()
        val tag = requireNotNull(dao.getById(id)) { "no tag $id" }
        val result = TagRules.validateRename(tag.name, raw, dao.getAll().map { it.name })
        if (result is TagRenameResult.Ok) dao.rename(id, result.name)
        result
    }

    /** 删标签：只去掉账上的这个标签，账和金额不变。 */
    suspend fun delete(id: Long) = db.tagDao().deleteById(id)
}
