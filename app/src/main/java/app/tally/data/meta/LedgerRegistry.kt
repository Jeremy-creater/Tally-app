package app.tally.data.meta

import androidx.room.withTransaction
import app.tally.core.backup.AutoBackupError
import app.tally.core.backup.AutoBackupFailure
import app.tally.core.backup.AutoBackupSettings
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerList
import app.tally.core.ledger.LedgerName
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerSlot
import app.tally.core.ledger.LedgerType

/** 登记表里的一本账本。[sortOrder] 是它在列表里的位置（0 起、连续）。 */
data class Ledger(val id: Long, val name: String, val type: LedgerType, val colorKey: String, val iconKey: String, val sortOrder: Int)

/** 整机恢复要暂存的一本账本。 */
data class NewLedgerRow(val name: String, val type: LedgerType, val colorKey: String, val iconKey: String)

/** 新建账本的结果：新账本的 id，或者名字哪里不行（[LedgerNameResult] 里除 Ok 以外的一种）。 */
sealed interface LedgerCreateResult {
    data class Created(val id: Long) : LedgerCreateResult
    data class Rejected(val reason: LedgerNameResult) : LedgerCreateResult
}

/**
 * 账本登记表（meta.db）。每个改动都在一个事务里：先按 core 的 [LedgerList] / [LedgerName] 规则算出结果，
 * 被拒绝时什么都不写；成功后把排序号重新编成 0..n-1。
 * 标了“正在删”的账本不出现在 [list] 里、不能再改，也不参与重名检查，只能用 [delete] 删完。
 * 这里只管登记表，不碰账本文件——开库、删文件是 LedgerHub 的事。
 */
class LedgerRegistry(private val db: MetaDatabase) {
    private val dao = db.ledgerDao()
    private val settings = db.settingDao()

    /** 正常的账本（不含正在删的），按排序。 */
    suspend fun list(): List<Ledger> = live().map { it.toLedger() }

    suspend fun create(type: LedgerType, name: String, iconKey: String, colorKey: String): LedgerCreateResult = db.withTransaction {
        val rows = live()
        when (val checked = LedgerName.validate(name, rows.associate { it.id to it.name })) {
            is LedgerNameResult.Ok -> {
                val id = dao.insert(LedgerEntity(name = checked.name, type = type.encode(), colorKey = colorKey, iconKey = iconKey, sortOrder = rows.size))
                LedgerCreateResult.Created(id)
            }
            else -> LedgerCreateResult.Rejected(checked)
        }
    }

    /** 改名，规则同 [LedgerName.validate]（改成自己原名可以）。没有这本账本是调用方的错，抛 [IllegalArgumentException]。 */
    suspend fun rename(id: Long, raw: String): LedgerNameResult = db.withTransaction {
        val rows = live()
        require(rows.any { it.id == id }) { "no ledger $id" }
        val checked = LedgerName.validate(raw, rows.associate { it.id to it.name }, selfId = id)
        if (checked is LedgerNameResult.Ok) dao.setName(id, checked.name)
        checked
    }

    /**
     * 一次改名字、图标、颜色（管理账本页的“保存”），在一个事务里：名字不行（规则同 [rename]）或中途写失败时什么都不改。
     * 没有这本账本是调用方的错，抛 [IllegalArgumentException]。
     */
    suspend fun edit(id: Long, raw: String, iconKey: String, colorKey: String): LedgerNameResult = db.withTransaction {
        val rows = live()
        require(rows.any { it.id == id }) { "no ledger $id" }
        val checked = LedgerName.validate(raw, rows.associate { it.id to it.name }, selfId = id)
        if (checked is LedgerNameResult.Ok) {
            dao.setName(id, checked.name)
            dao.setIcon(id, iconKey)
            dao.setColor(id, colorKey)
        }
        checked
    }

    /**
     * 把磁盘上还在、登记表里却没有的账本 [id] 登记回来（决策 17：meta.db 丢了时不丢账本文件），保留原来的 id，排在最后。
     * 名字是“恢复的账本 <id>”（被占了或太长时换一个，见 [recoveredName]），默认图标和颜色。
     * 用原来的 id 插入会把 AUTOINCREMENT 的序号推到至少 [id]，以后新建的账本不会再用到这个文件名。
     */
    suspend fun recover(id: Long, type: LedgerType): Ledger = db.withTransaction {
        val rows = live()
        require(dao.all().none { it.id == id }) { "ledger $id is registered" }
        val name = recoveredName(id, rows.associate { it.id to it.name })
        val entity = LedgerEntity(
            id = id,
            name = name,
            type = type.encode(),
            colorKey = LedgerPalette.colors.first().key,
            iconKey = LedgerDefaults.icon(type),
            sortOrder = (rows.maxOfOrNull { it.sortOrder } ?: -1) + 1,
        )
        dao.insert(entity)
        renumber(LedgerList.of((rows + entity).map { LedgerSlot(it.id, it.sortOrder) }))
        live().single { it.id == id }.toLedger()
    }

    /** 改颜色；没有这本（或正在删）返回 false，什么都不改。 */
    suspend fun setColor(id: Long, colorKey: String): Boolean = db.withTransaction {
        live().any { it.id == id } && dao.setColor(id, colorKey) == 1
    }

    /** 改图标；没有这本（或正在删）返回 false，什么都不改。 */
    suspend fun setIcon(id: Long, iconKey: String): Boolean = db.withTransaction {
        live().any { it.id == id } && dao.setIcon(id, iconKey) == 1
    }

    /** 挪到第 [toIndex] 位（超出范围夹到两头）；没有这本返回 false，什么都不改。 */
    suspend fun move(id: Long, toIndex: Int): Boolean = db.withTransaction {
        val list = liveList(live()) ?: return@withTransaction false
        if (id !in list.ids) return@withTransaction false
        renumber(list.move(id, toIndex))
        true
    }

    /**
     * 删掉一行。正常账本按 [LedgerList.delete] 的规则（只剩一本不能删）；标了正在删的账本直接删完。
     * 这本账本的密码（[LedgerLockKeys]）在同一个事务里一起删（F22-7）。返回删后剩下的正常账本。
     */
    suspend fun delete(id: Long): LedgerDeleteResult = db.withTransaction {
        val all = dao.all()
        val row = all.firstOrNull { it.id == id } ?: return@withTransaction LedgerDeleteResult.NotFound
        val rows = all.filter { !it.deleting }
        // markDeleting 从不标最后一本正常账本，所以这里总还剩至少一本。
        val list = checkNotNull(liveList(rows)) { "ledger registry has no live ledger" }
        if (row.deleting) {
            dao.delete(id)
            LedgerLockKeys.deleteFor(settings, id)
            renumber(list)
            return@withTransaction LedgerDeleteResult.Deleted(list)
        }
        val result = list.delete(id)
        if (result is LedgerDeleteResult.Deleted) {
            dao.delete(id)
            LedgerLockKeys.deleteFor(settings, id)
            renumber(result.list)
        }
        result
    }

    /** 给要删的账本打“正在删”标记（删文件之前做），守卫同 [delete]。之后它不再列出。 */
    suspend fun markDeleting(id: Long): LedgerDeleteResult = db.withTransaction {
        val list = liveList(live()) ?: return@withTransaction LedgerDeleteResult.NotFound
        val result = list.delete(id)
        if (result is LedgerDeleteResult.Deleted) {
            dao.markDeleting(id)
            renumber(result.list)
        }
        result
    }

    /** 标了正在删、还没删完的账本 id。 */
    suspend fun markedForDeletion(): List<Long> = dao.all().filter { it.deleting }.map { it.id }.sorted()

    // ---------- 整机恢复：暂存 → 一次提交（或丢弃） ----------

    /**
     * 暂存要恢复的账本：插成“正在删”的行拿到新 id，一个事务。提交前它们不出现在 [list] 里，
     * 中途被杀掉的话，下次启动对账会把它们连文件一起删掉。返回的 id 和 [ledgers] 一一对应。
     */
    suspend fun stage(ledgers: List<NewLedgerRow>): List<Long> = db.withTransaction {
        ledgers.mapIndexed { i, l ->
            dao.insert(
                LedgerEntity(name = l.name, type = l.type.encode(), colorKey = l.colorKey, iconKey = l.iconKey, sortOrder = i, deleting = true),
            )
        }
    }

    /**
     * 整机恢复唯一的提交点，一个事务：暂存行按 [staged] 的顺序转正，原有账本全部标成“正在删”，
     * 写上次用的账本和自动记账目标（[target] 为 null 时清掉），全部投资账本密码清掉（F22-7）。返回被换掉的账本 id。
     */
    suspend fun commitReplace(staged: List<Long>, lastUsed: Long, target: Long?): List<Long> = db.withTransaction {
        val replaced = live().map { it.id }
        staged.forEachIndexed { i, id -> check(dao.activate(id, i) == 1) { "staged ledger $id is gone" } }
        replaced.forEach { dao.markDeleting(it) }
        setLastUsed(lastUsed)
        if (target != null) setTarget(target) else settings.delete(KEY_TARGET)
        LedgerLockKeys.deleteAll(settings)
        replaced
    }

    /** 只新增暂存的这一本，排在最后；别的账本和指向不动。全部投资账本密码清掉（F22-7：恢复后要重新设）。 */
    suspend fun commitAppend(staged: Long) = db.withTransaction {
        check(dao.activate(staged, live().size) == 1) { "staged ledger $staged is gone" }
        LedgerLockKeys.deleteAll(settings)
    }

    /** 去掉一行“正在删”的账本（暂存作废，或旧账本的文件已经删掉）。正常账本的行不会被它删掉。 */
    suspend fun discard(id: Long) = db.withTransaction {
        if (dao.all().any { it.id == id && it.deleting }) dao.delete(id)
    }

    suspend fun lastUsed(): Long? = settings.get(KEY_LAST)?.toLongOrNull()

    suspend fun setLastUsed(id: Long) = settings.put(KEY_LAST, id.toString())

    /** 上次用过的投资账本（分享图片进来时切到它）；没记过是 null。 */
    suspend fun lastInvestment(): Long? = settings.get(KEY_LAST_INVEST)?.toLongOrNull()

    suspend fun setLastInvestment(id: Long) = settings.put(KEY_LAST_INVEST, id.toString())

    /** 存下的自动记账/小部件目标账本；没存过是 null（怎么选由 TargetLedger.resolve 决定）。 */
    suspend fun target(): Long? = settings.get(KEY_TARGET)?.toLongOrNull()

    suspend fun setTarget(id: Long) = settings.put(KEY_TARGET, id.toString())

    /** 最近一次整机备份写成功的时间（毫秒）；没记过是 null（PRD F21-1）。 */
    suspend fun lastBackupAt(): Long? = settings.get(KEY_LAST_BACKUP)?.toLongOrNull()

    suspend fun setLastBackupAt(millis: Long) = settings.put(KEY_LAST_BACKUP, millis.toString())

    /** 自动备份的三个设置（F21-8～F21-12）；没选文件夹时三个都应该没有。存的失败原因读不懂时按 [AutoBackupError.decode] 处理。 */
    suspend fun autoBackupSettings(): AutoBackupSettings = AutoBackupSettings(
        folder = settings.get(KEY_AUTO_FOLDER),
        lastAt = settings.get(KEY_AUTO_LAST)?.toLongOrNull(),
        error = AutoBackupError.decode(settings.get(KEY_AUTO_ERROR)),
    )

    /** 选了（或换了）文件夹：记下 [uri]，上次自动备份时间和失败原因清掉（F21-12）。 */
    suspend fun setAutoFolder(uri: String) = db.withTransaction {
        settings.put(KEY_AUTO_FOLDER, uri)
        settings.delete(KEY_AUTO_LAST)
        settings.delete(KEY_AUTO_ERROR)
    }

    /** 关掉自动备份：三个设置全删（F21-12）。 */
    suspend fun disableAutoBackup() = db.withTransaction {
        settings.delete(KEY_AUTO_FOLDER)
        settings.delete(KEY_AUTO_LAST)
        settings.delete(KEY_AUTO_ERROR)
    }

    /**
     * 自动备份写成功：手动的“上次备份”（F21-1）记成 [at]；开着时自动备份时间也记成 [at]、失败原因清掉。
     * 已经关掉（中途被关）就只记手动的那个，不让关着的自动备份又冒出设置来。
     * 给了 [expectedFolder] 时，现在的文件夹不是它（备份途中换了文件夹）也只记手动的那个：这次的结果不属于新文件夹。
     */
    suspend fun markAutoBackedUp(at: Long, expectedFolder: String? = null) = db.withTransaction {
        settings.put(KEY_LAST_BACKUP, at.toString())
        val folder = settings.get(KEY_AUTO_FOLDER)
        if (folder != null && (expectedFolder == null || folder == expectedFolder)) {
            settings.put(KEY_AUTO_LAST, at.toString())
            settings.delete(KEY_AUTO_ERROR)
        }
    }

    /**
     * 自动备份失败：开着时记下时间和原因（F21-11），两个时间都不动；已经关掉就什么都不记。
     * 给了 [expectedFolder] 而现在的文件夹不是它时也不记。
     */
    suspend fun markAutoFailed(at: Long, reason: AutoBackupFailure, expectedFolder: String? = null) = db.withTransaction {
        val folder = settings.get(KEY_AUTO_FOLDER)
        if (folder != null && (expectedFolder == null || folder == expectedFolder)) {
            settings.put(KEY_AUTO_ERROR, AutoBackupError.encode(at, reason))
        }
    }

    private suspend fun live(): List<LedgerEntity> = dao.all().filter { !it.deleting }

    private fun liveList(rows: List<LedgerEntity>): LedgerList? =
        if (rows.isEmpty()) null else LedgerList.of(rows.map { LedgerSlot(it.id, it.sortOrder) })

    private suspend fun renumber(list: LedgerList) {
        for (slot in list.slots) dao.setSortOrder(slot.id, slot.sortOrder)
    }

    private fun LedgerEntity.toLedger() = Ledger(
        id = id,
        name = name,
        type = requireNotNull(LedgerType.decode(type)) { "ledger $id has unknown type $type" },
        colorKey = colorKey,
        iconKey = iconKey,
        sortOrder = sortOrder,
    )

    companion object {
        /**
         * 恢复的账本用的名字：优先“恢复的账本 <id>”；和别的账本重名就加“-2”“-3”……；太长就去掉空格、缩短前缀，
         * 最后连 id 也不带。[taken] 是现有账本 id → 名字。总能找到一个过得了 [LedgerName.validate] 的名字：
         * 重名的最多 [taken] 个，所以序号试到 taken.size + 1 一定有空的。
         */
        internal fun recoveredName(id: Long, taken: Map<Long, String>): String {
            val stems = listOf("恢复的账本 $id", "恢复的账本$id", "恢复 $id", "恢复$id", "恢复的账本")
            for (stem in stems) {
                for (k in 1..taken.size + 1) {
                    val name = if (k == 1) stem else "$stem-$k"
                    if (LedgerName.validate(name, taken) is LedgerNameResult.Ok) return name
                }
            }
            error("no recovered name for ledger $id")
        }

        const val KEY_TARGET = "target.ledgerId"
        const val KEY_LAST_BACKUP = "backup.lastAt"
        const val KEY_AUTO_FOLDER = "backup.autoFolder"
        const val KEY_AUTO_LAST = "backup.autoLastAt"
        const val KEY_AUTO_ERROR = "backup.autoError"
        const val KEY_LAST = "ledger.lastId"
        const val KEY_LAST_INVEST = "ledger.lastInvestId"
    }
}
