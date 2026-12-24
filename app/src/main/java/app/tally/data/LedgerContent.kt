package app.tally.data

import androidx.room.withTransaction
import app.tally.core.backup.BackupCategory
import app.tally.core.backup.BackupCategoryBudget
import app.tally.core.backup.BackupCash
import app.tally.core.backup.BackupEntry
import app.tally.core.backup.BackupEntryTag
import app.tally.core.backup.BackupExchange
import app.tally.core.backup.BackupMarket
import app.tally.core.backup.BackupMerchantRule
import app.tally.core.backup.BackupPendingPayment
import app.tally.core.backup.BackupPortfolio
import app.tally.core.backup.BackupPrice
import app.tally.core.backup.BackupRecurringRule
import app.tally.core.backup.BackupSecurity
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.BackupTag
import app.tally.core.backup.BackupTrade
import app.tally.core.backup.InvestBackup
import app.tally.core.backup.LocalUnrecognized
import app.tally.core.category.CategoryIcons
import app.tally.core.category.CategoryNode
import app.tally.core.invest.InvestCurrency
import app.tally.data.entity.CategoryBudgetEntity
import app.tally.data.entity.CategoryEntity
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.EntryTagCrossRef
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.entity.RecurringRuleEntity
import app.tally.data.entity.SeenNotificationEntity
import app.tally.data.entity.SettingEntity
import app.tally.data.entity.TagEntity
import app.tally.data.entity.UnrecognizedNotificationEntity
import app.tally.data.invest.InvestCashEntity
import app.tally.data.invest.InvestExchangeEntity
import app.tally.data.invest.InvestMarketEntity
import app.tally.data.invest.InvestPortfolioEntity
import app.tally.data.invest.InvestPriceEntity
import app.tally.data.invest.InvestSecurityEntity
import app.tally.data.invest.InvestTradeEntity

/*
 * 一本账本的库和备份内容互转：单本备份（BackupRepository）和整机备份（LedgerHub）共用。
 * 这里只碰传进来的这一个库，不通知任何人（不重定闹钟），所以可以在 hub 的锁里调用。
 */

/** 只属于这台手机的设置键开头：应用锁、自动记账开关。备份里不带，恢复时也不导入。 */
private val LOCAL_PREFIXES = listOf(BackupRepository.LOCK_PREFIX, "auto.")

private fun portable(key: String): Boolean = LOCAL_PREFIXES.none(key::startsWith)

/** 收支账本的全部内容（第 5 版），一个事务里读。 */
internal suspend fun TallyDatabase.readCashbook(createdAt: Long): BackupSnapshot = withTransaction {
    val dao = backupDao()
    BackupSnapshot(
        createdAt = createdAt,
        categories = categoryDao().getAll().map {
            BackupCategory(it.id, it.parentId, it.type, it.name, it.sortOrder, it.hidden, it.icon)
        },
        tags = dao.tags().map { BackupTag(it.id, it.name) },
        entries = entryDao().getAll().map {
            BackupEntry(
                it.id, it.type, it.cnyCents, it.currency, it.originalCents, it.rateMicros, it.categoryId, it.occurredAt, it.note,
                it.createdAt, it.source,
            )
        },
        entryTags = dao.entryTags().map { BackupEntryTag(it.entryId, it.tagId) },
        settings = dao.portableSettings().associate { it.key to it.value },
        categoryBudgets = dao.categoryBudgets().map { BackupCategoryBudget(it.categoryId, it.cents) },
        recurringRules = dao.recurringRules().map {
            BackupRecurringRule(
                it.id, it.type, it.categoryId, it.currency, it.originalCents, it.note, it.frequency,
                it.startDay, it.handledThroughDay, it.lastGeneratedDay, it.paused, it.createdAt,
            )
        },
        merchantRules = notificationDao().merchantRules().map { BackupMerchantRule(it.merchant, it.type, it.categoryId, it.trusted) },
        pendingPayments = dao.pendingPayments().map {
            BackupPendingPayment(it.id, it.identity, it.type, it.cents, it.merchant, it.occurredAt, it.createdAt, it.source)
        },
    )
}

/** 图标空着的分类（旧版本的备份都是）按名字配默认图标。 */
private fun filledCategories(s: BackupSnapshot): List<CategoryNode> =
    CategoryIcons.fill(s.categories.map { CategoryNode(it.id, it.parentId, it.type, it.name, it.sortOrder, it.hidden, it.icon) })

/**
 * 把收支账本换成 [s] 的内容，一个事务：要么全成，要么一行不变。这台手机的设置（`lock.*`、`auto.*`）、
 * 没认出的通知和处理过的通知身份原样留着；[s] 里待确认账的身份记成处理过。调用前要先检查过 [s]。
 */
internal suspend fun TallyDatabase.replaceCashbook(s: BackupSnapshot): Unit = withTransaction {
    val dao = backupDao()
    dao.clearEntryTags()
    dao.clearEntries()
    dao.clearTags()
    // 周期账不允许它用的分类被删，所以要在分类之前清掉。
    dao.clearRecurringRules()
    dao.clearCategoryBudgets()
    dao.clearMerchantRules()
    dao.clearPendingPayments()
    dao.clearCategories()
    dao.clearPortableSettings()
    dao.unlinkSeenEntries()
    // 自增计数从备份里的最大 id 重新开始：下面按原 id 写入时 SQLite 会把计数推到各表最大 id。
    openHelper.writableDatabase.execSQL("DELETE FROM sqlite_sequence WHERE name IN ('category', 'entry', 'tag', 'recurring_rule', 'pending_payment')")

    // 分类引用自己的表：先写一级，再写二级。
    val (parents, children) = filledCategories(s).partition { it.parentId == null }
    dao.insertCategories(
        (parents + children).map { CategoryEntity(it.id, it.parentId, it.type, it.name, it.sortOrder, it.hidden, it.icon) },
    )
    dao.insertTags(s.tags.map { TagEntity(it.id, it.name) })
    dao.insertEntries(
        s.entries.map {
            EntryEntity(
                it.id, it.type, it.cnyCents, it.currency, it.originalCents, it.rateMicros, it.categoryId, it.occurredAt, it.note,
                it.createdAt, it.source,
            )
        },
    )
    dao.insertEntryTags(s.entryTags.map { EntryTagCrossRef(it.entryId, it.tagId) })
    dao.insertCategoryBudgets(s.categoryBudgets.map { CategoryBudgetEntity(it.categoryId, it.cents) })
    dao.insertRecurringRules(
        s.recurringRules.map {
            RecurringRuleEntity(
                it.id, it.type, it.categoryId, it.currency, it.originalCents, it.note, it.frequency,
                it.startDay, it.handledThroughDay, it.lastGeneratedDay, it.paused, it.createdAt,
            )
        },
    )
    dao.insertMerchantRules(s.merchantRules.map { MerchantRuleEntity(it.merchant, it.type, it.categoryId, it.trusted) })
    dao.insertPendingPayments(
        s.pendingPayments.map {
            PendingPaymentEntity(it.id, it.identity, it.type, it.cents, it.merchant, it.occurredAt, it.createdAt, it.source)
        },
    )
    for (p in s.pendingPayments) notificationDao().insertSeenIfNew(SeenNotificationEntity(p.identity, p.createdAt, entryId = null))
    dao.insertSettings(s.settings.filterKeys(::portable).map { (k, v) -> SettingEntity(k, v) })
}

/** 投资账本的全部内容，一个事务里读（读到的是同一时刻的状态）。 */
internal suspend fun TallyDatabase.readInvest(): InvestBackup = withTransaction {
    val dao = investDao()
    InvestBackup(
        portfolios = dao.portfolios().map { BackupPortfolio(it.id, it.name, it.currency.code, it.targetBp, it.sortOrder, it.colorKey) },
        markets = dao.markets().map { BackupMarket(it.id, it.name) },
        securities = dao.allSecurities().map { BackupSecurity(it.id, it.portfolioId, it.marketId, it.name, it.code, it.sortOrder) },
        trades = dao.allTrades().map {
            BackupTrade(it.id, it.securityId, it.type, it.occurredAt, it.qtyE8, it.priceE8, it.fee, it.gross, it.note)
        },
        prices = dao.allPrices().map { BackupPrice(it.id, it.securityId, it.priceE8, it.enteredAt) },
        exchanges = dao.allExchanges().map {
            BackupExchange(
                it.id, it.occurredAt, it.fromCurrency.code, it.fromMinor, it.toCurrency.code, it.toE8, it.channel, it.note,
                it.fromExternal, it.toExternal,
            )
        },
        cash = dao.allCash().map { BackupCash(it.id, it.occurredAt, it.kind, it.currency.code, it.amountE8, it.channel, it.note) },
        settings = settingDao().all().filter { portable(it.key) }.associate { it.key to it.value },
    )
}

private fun currency(code: String): InvestCurrency = requireNotNull(InvestCurrency.fromCode(code)) { "unknown currency $code" }

/** 把投资账本的内容按原 id 写进一个空库，一个事务。调用前要先检查过 [data]。 */
internal suspend fun TallyDatabase.writeInvest(data: InvestBackup): Unit = withTransaction {
    val dao = investDao()
    data.portfolios.forEach {
        dao.insertPortfolio(InvestPortfolioEntity(it.id, it.name, currency(it.currency), it.targetBp, it.sortOrder, it.colorKey))
    }
    data.markets.forEach { dao.insertMarket(InvestMarketEntity(it.id, it.name)) }
    data.securities.forEach {
        dao.insertSecurity(InvestSecurityEntity(it.id, it.portfolioId, it.marketId, it.name, it.code, it.sortOrder))
    }
    data.trades.forEach {
        dao.insertTrade(InvestTradeEntity(it.id, it.securityId, it.type, it.occurredAt, it.qtyE8, it.priceE8, it.fee, it.gross, it.note))
    }
    data.prices.forEach { dao.insertPrice(InvestPriceEntity(it.id, it.securityId, it.priceE8, it.enteredAt)) }
    data.exchanges.forEach {
        dao.insertExchange(
            InvestExchangeEntity(
                it.id, it.occurredAt, currency(it.fromCurrency), it.fromMinor, currency(it.toCurrency), it.toE8, it.channel, it.note,
                it.fromExternal, it.toExternal,
            ),
        )
    }
    data.cash.forEach {
        dao.insertCash(InvestCashEntity(it.id, it.occurredAt, it.kind, currency(it.currency), it.amountE8, it.channel, it.note))
    }
    data.settings.filterKeys(::portable).forEach { (key, value) -> settingDao().put(key, value) }
}

/**
 * 一本账本里只属于这台手机的东西。[auto] 是 `auto.*` 设置，[seen] 是处理过的通知身份 → 处理时间。
 */
internal data class DeviceState(
    val auto: Map<String, String> = emptyMap(),
    val seen: Map<String, Long> = emptyMap(),
    val unrecognized: List<LocalUnrecognized> = emptyList(),
)

internal suspend fun TallyDatabase.readDeviceState(): DeviceState = withTransaction {
    DeviceState(
        auto = settingDao().all().filter { it.key.startsWith("auto.") }.associate { it.key to it.value },
        seen = notificationDao().seenAll().associate { it.identity to it.seenAt },
        unrecognized = notificationDao().unrecognized().map { LocalUnrecognized(it.source, it.title, it.text, it.postedAt) },
    )
}

/** 记成处理过（不指向任何一笔账）；已经记过的不动。 */
internal suspend fun TallyDatabase.markSeen(seen: Map<String, Long>): Unit = withTransaction {
    seen.forEach { (identity, at) -> notificationDao().insertSeenIfNew(SeenNotificationEntity(identity, at, entryId = null)) }
}

/** 写进一个新库。 */
internal suspend fun TallyDatabase.writeDeviceState(state: DeviceState): Unit = withTransaction {
    state.auto.forEach { (key, value) -> settingDao().put(key, value) }
    markSeen(state.seen)
    // 读出来是新的在前：倒着写，id 仍然越新越大
    state.unrecognized.asReversed().forEach {
        notificationDao().insertUnrecognized(UnrecognizedNotificationEntity(source = it.source, title = it.title, text = it.text, postedAt = it.postedAt))
    }
}

/** 比较内容用：不看先后和备份时间，恢复时会补上的图标也补上。 */
private fun BackupSnapshot.comparable(): BackupSnapshot {
    fun <T> List<T>.sorted() = sortedBy { it.toString() }
    val icons = filledCategories(this).associate { it.id to it.icon }
    return copy(
        createdAt = 0,
        categories = categories.map { it.copy(icon = icons.getValue(it.id)) }.sorted(),
        tags = tags.sorted(),
        entries = entries.sorted(),
        entryTags = entryTags.sorted(),
        settings = settings.filterKeys(::portable),
        categoryBudgets = categoryBudgets.sorted(),
        recurringRules = recurringRules.sorted(),
        merchantRules = merchantRules.sorted(),
        pendingPayments = pendingPayments.sorted(),
    )
}

private fun InvestBackup.comparable(): InvestBackup {
    fun <T> List<T>.sorted() = sortedBy { it.toString() }
    return InvestBackup(
        portfolios.sorted(), markets.sorted(), securities.sorted(), trades.sorted(), prices.sorted(), exchanges.sorted(),
        cash.sorted(), settings.filterKeys(::portable),
    )
}

/** 读回收支账本比对全部内容（不只是条数）；对不上抛 [IllegalStateException]。 */
internal suspend fun TallyDatabase.verifyCashbook(expected: BackupSnapshot) {
    check(readCashbook(0).comparable() == expected.comparable()) { "restored cashbook differs from the backup" }
}

internal suspend fun TallyDatabase.verifyInvest(expected: InvestBackup) {
    check(readInvest().comparable() == expected.comparable()) { "restored investment ledger differs from the backup" }
}

internal suspend fun TallyDatabase.verifyDeviceState(expected: DeviceState) {
    val actual = readDeviceState()
    val same = actual.auto == expected.auto && actual.seen.keys == expected.seen.keys &&
        actual.unrecognized.sortedBy { it.toString() } == expected.unrecognized.sortedBy { it.toString() }
    check(same) { "restored device state differs" }
}
