package app.tally.data

import androidx.room.withTransaction
import app.tally.core.entry.ValidEntry
import app.tally.core.notify.EntrySource
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.EntryTagCrossRef

/** 存着的一笔账：数据库 id + 内容 + 来源（从通知记下的才有）。 */
data class StoredEntry(val id: Long, val entry: ValidEntry, val source: EntrySource? = null)

/**
 * 账目的增删改查（含标签）。只存已通过 EntryValidator 的内容，金额和汇率原样存、原样读，不重算。
 * 新增一笔会顺带记下该类型“上次用的分类”（见 [SettingsRepository]）；修改不会。
 */
class EntryRepository(private val db: TallyDatabase, private val clock: () -> Long = System::currentTimeMillis) {
    private val tags = TagRepository(db)
    private val settings = SettingsRepository(db)

    suspend fun add(entry: ValidEntry): Long = db.withTransaction {
        val id = db.entryDao().insert(entry.toEntity(id = 0, createdAt = clock()))
        attachTags(id, entry.tags)
        settings.setLastUsedCategory(entry.type, entry.categoryId)
        id
    }

    /** 整笔替换内容，标签也整体替换；id、创建时间和来源不变。 */
    suspend fun update(id: Long, entry: ValidEntry) = db.withTransaction {
        val old = requireNotNull(db.entryDao().getById(id)) { "no entry $id" }
        db.entryDao().update(entry.toEntity(id = id, createdAt = old.createdAt).copy(source = old.source))
        db.tagDao().clearEntryTags(id)
        attachTags(id, entry.tags)
    }

    /** 删账，连带删它的标签标记；标签本身保留。 */
    suspend fun delete(id: Long) {
        db.entryDao().deleteById(id)
    }

    suspend fun getById(id: Long): StoredEntry? = db.withTransaction {
        db.entryDao().getById(id)?.let { load(it) }
    }

    /** 发生时间在 [fromInclusive, toExclusive) 内的账。 */
    suspend fun between(fromInclusive: Long, toExclusive: Long): List<StoredEntry> = db.withTransaction {
        db.entryDao().between(fromInclusive, toExclusive).map { load(it) }
    }

    private suspend fun load(e: EntryEntity): StoredEntry = StoredEntry(
        e.id,
        ValidEntry(
            type = e.type,
            cnyCents = e.cnyCents,
            currency = e.currency,
            originalCents = e.originalCents,
            rateMicros = e.rateMicros,
            categoryId = e.categoryId,
            occurredAt = e.occurredAt,
            note = e.note,
            tags = db.tagDao().tagsOf(e.id).map { it.name }.toSet(),
        ),
        e.source,
    )

    private suspend fun attachTags(entryId: Long, names: Set<String>) {
        // 两个写法不同的名字可能整理成同一个标签，所以先按 id 去重
        val ids = names.mapNotNull { (tags.getOrCreate(it) as? TagIdResult.Ok)?.id }.toSet()
        for (tagId in ids) db.tagDao().insertEntryTag(EntryTagCrossRef(entryId, tagId))
    }

    private fun ValidEntry.toEntity(id: Long, createdAt: Long) = EntryEntity(
        id = id,
        type = type,
        cnyCents = cnyCents,
        currency = currency,
        originalCents = originalCents,
        rateMicros = rateMicros,
        categoryId = categoryId,
        occurredAt = occurredAt,
        note = note,
        createdAt = createdAt,
    )
}
