package app.tally.ledger

import app.tally.core.backup.AppBackup
import app.tally.core.backup.BackupSnapshot
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashKind
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.core.recurring.RecurringTemplate
import app.tally.core.recurring.RuleDraft
import app.tally.data.BackupRepository
import app.tally.data.IncomingNotification
import app.tally.data.IngestResult
import app.tally.data.category
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import app.tally.data.entity.SeenNotificationEntity
import app.tally.data.entity.UnrecognizedNotificationEntity
import app.tally.data.invest.at
import app.tally.data.invest.draft
import app.tally.data.invest.okId
import app.tally.data.invest.priceId
import app.tally.data.invest.savedId
import app.tally.data.invest.setBase
import app.tally.data.meta.LedgerCreateResult
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.notify.WECHAT
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/** 整机备份和恢复的 hub 测试共用（全部假数据、真文件）。读写尽量用原始 SQL，不经过要测的代码。 */

/** 进备份的表。 */
val BACKED_UP = setOf(
    "category", "entry", "tag", "entry_tag", "setting", "category_budget", "recurring_rule", "pending_payment", "merchant_rule",
    "invest_portfolio", "invest_market", "invest_security", "invest_trade", "invest_price", "invest_exchange", "invest_cash",
)

/** 只属于这台手机的表。 */
val LOCAL_TABLES = setOf("seen_notification", "unrecognized_notification")

/** 一个账本库里进备份的内容（不含 lock.*、auto.* 设置）。 */
fun LedgerFiles.backed(name: String): List<String> = dump(name).filter { row ->
    row.substringBefore(':') in BACKED_UP && !row.startsWith("setting: lock.") && !row.startsWith("setting: auto.")
}

fun LedgerFiles.rows(name: String, sql: String): List<String> = raw(name) { db ->
    db.rawQuery(sql, null).use { c ->
        buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { c.getString(it) ?: "null" }) }
    }
}

fun LedgerFiles.sql(name: String, statement: String) = raw(name) { it.execSQL(statement) }

/** 一本账本的本机状态。 */
data class Local(val auto: List<String>, val seen: List<String>, val unrecognized: List<String>)

fun LedgerFiles.local(name: String): Local = Local(
    rows(name, "SELECT `key`, value FROM setting WHERE `key` LIKE 'auto.%' ORDER BY `key`"),
    rows(name, "SELECT identity FROM seen_notification ORDER BY identity"),
    rows(name, "SELECT source, title, text, postedAt FROM unrecognized_notification ORDER BY postedAt, title"),
)

fun LedgerFiles.databases(): File = path(META).parentFile!!

/** databases 目录里的库文件（不含附属文件和占位的文件夹）。 */
fun LedgerFiles.dbFiles(): List<String> = listing().filter { it.endsWith(".db") && path(it).isFile }

/** 恢复之前手机上的一切。 */
data class Old(val dbs: List<String>, val dumps: Map<String, List<String>>)

fun LedgerFiles.snap(): Old = dbFiles().let { names -> Old(names, names.associateWith { dump(it) }) }

/** 和 [old] 一模一样：同样的库文件、每个库每一行都没变，没有多出来的附属文件。 */
fun LedgerFiles.assertOld(old: Old, label: String = "") {
    assertEquals("$label: database files", old.dbs, dbFiles())
    for (name in old.dbs) assertEquals("$label: rows of $name", old.dumps[name], dump(name))
    assertNoStraySidecars(label)
}

fun LedgerFiles.assertNoStraySidecars(label: String = "") {
    val stray = listing().filter { path(it).isFile }.filter { f ->
        val base = f.removeSuffix("-wal").removeSuffix("-shm").removeSuffix("-journal")
        base != f && !path(base).isFile
    }
    assertEquals("$label: sidecars without a database", emptyList<String>(), stray)
}

/** 登记表里正常的账本：id，按排序。 */
fun LedgerFiles.liveIds(): List<Long> = rows(META, "SELECT id FROM ledger WHERE deleting = 0 ORDER BY sortOrder, id").map { it.toLong() }

fun LedgerFiles.stagedIds(): List<Long> = rows(META, "SELECT id FROM ledger WHERE deleting = 1 ORDER BY id").map { it.toLong() }

fun LedgerFiles.liveNames(): List<String> = rows(META, "SELECT name FROM ledger WHERE deleting = 0 ORDER BY sortOrder, id")

/** 整台手机按账本位置描述（不含 id）：登记行、每本进备份的内容和本机状态、上次用的和目标账本排第几。 */
data class Phone(
    val ledgers: List<String>,
    val books: List<List<String>>,
    val locals: List<Local>,
    val lastUsed: Int,
    val target: Int,
)

fun LedgerFiles.phone(): Phone {
    val ids = liveIds()
    val names = ids.map { LedgerHub.fileName(it) }
    return Phone(
        ledgers = rows(META, "SELECT name, type, color, icon FROM ledger WHERE deleting = 0 ORDER BY sortOrder, id"),
        books = names.map { backed(it) },
        locals = names.map { local(it) },
        lastUsed = ids.indexOf(setting(META, "ledger.lastId")?.toLong()),
        target = ids.indexOf(setting(META, "target.ledgerId")?.toLong()),
    )
}

/**
 * 把 [from] 备份恢复到同样账本设置（自动记账没改过）的手机上应该得到的样子：数据和排列照旧；
 * 处理过的身份是全部收支账本的并集，没认出的通知只在目标账本，自动记账开关按原账本。
 */
fun expectedAfterRestore(from: Phone): Phone {
    val cash = from.ledgers.map { it.split('|')[1] == LedgerType.CASHBOOK.encode() }
    val union = from.locals.flatMapIndexed { i, l -> if (cash[i]) l.seen else emptyList() }.distinct().sorted()
    return from.copy(
        locals = from.locals.mapIndexed { i, l ->
            if (!cash[i]) Local(emptyList(), emptyList(), emptyList())
            else Local(l.auto, union, if (i == from.target) l.unrecognized else emptyList())
        },
    )
}

/** 恢复完（或提交之后重启）应该是：全部是新账本（id 都大于 [oldIds]），内容等于 [expected]，没有别的库文件。 */
fun LedgerFiles.assertNew(expected: Phone, oldIds: List<Long>, label: String = "") {
    val ids = liveIds()
    assertTrue("$label: new ids $ids must be above $oldIds", ids.all { it > oldIds.max() })
    val actual = phone()
    assertEquals("$label: ledger rows", expected.ledgers, actual.ledgers)
    for (i in expected.books.indices) assertEquals("$label: data of ledger #$i", expected.books[i], actual.books[i])
    for (i in expected.locals.indices) assertEquals("$label: local state of ledger #$i", expected.locals[i], actual.locals[i])
    assertEquals("$label: last used", expected.lastUsed, actual.lastUsed)
    assertEquals("$label: target", expected.target, actual.target)
    assertEquals("$label: files", (listOf(META) + ids.map { LedgerHub.fileName(it) }).sorted(), dbFiles())
    assertEquals("$label: no rows left over", ids.size, count(META, "ledger"))
    assertEquals("$label: sort orders", ids.indices.toList(), sortOrders())
    assertNoStraySidecars(label)
}

/** 复制整个 databases 目录（含 -wal/-shm/-journal），像在这一刻被杀掉。 */
fun LedgerFiles.copyDatabases(only: (String) -> Boolean = { true }): File {
    val to = Files.createTempDirectory("tally-kill").toFile()
    databases().listFiles().orEmpty().filter { it.isFile && only(it.name) }.forEach { it.copyTo(File(to, it.name)) }
    return to
}

/** 把一份复制装回 databases 目录（先关掉一切、清空目录）。 */
fun LedgerFiles.install(copy: File) {
    cleanUp()
    databases().listFiles().orEmpty().forEach { it.deleteRecursively() }
    databases().mkdirs()
    copy.listFiles().orEmpty().forEach { it.copyTo(File(databases(), it.name)) }
}

fun <T> timed(millis: Long = 60_000, block: suspend kotlinx.coroutines.CoroutineScope.() -> T): T = runBlocking { withTimeout(millis) { block() } }

// ---------- hub 操作 ----------

fun created(result: LedgerCreateResult): Long {
    if (result !is LedgerCreateResult.Created) fail("expected Created, got $result")
    return (result as LedgerCreateResult.Created).id
}

suspend fun LedgerHub.book(id: Long): LedgerContainer = checkNotNull(withLedger(id) { it }) { "ledger $id not obtainable" }

suspend fun LedgerHub.backup(): AppBackup {
    val result = backupAll()
    if (result !is HubBackup.Ok) fail("expected Ok, got $result")
    return (result as HubBackup.Ok).backup
}

suspend fun LedgerHub.restoreOk(backup: AppBackup) = assertEquals(HubRestore.Ok, restoreAll(backup))

/** 账本 [id] 现在的第 5 版快照。 */
suspend fun LedgerHub.snapshotOf(files: LedgerFiles, id: Long): BackupSnapshot =
    BackupRepository(book(id).db, androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, { files.now }).snapshot()

suspend fun addEntry(c: LedgerContainer, cents: Long, note: String = "", tags: Set<String> = emptySet()): Long = c.entries.add(
    ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, c.db.category("三餐").id, UiFixture.now, note, tags),
)

fun payment(cents: Long, at: Long = UiFixture.now) =
    IncomingNotification(WECHAT, "微信支付", "已支付¥${cents / 100}.${"%02d".format(cents % 100)}", at, at)

suspend fun LedgerHub.ingest(n: IncomingNotification): IngestResult? = withTarget { it.notifications.ingest(n) }

fun rule(categoryId: Long, start: String, cents: Long = 300_000) = RuleDraft(
    RecurringTemplate(EntryType.EXPENSE, categoryId, Currency.CNY, cents, "假房租"),
    Frequency.MONTHLY,
    LocalDate.parse(start),
    null,
)

/** 投资账本：两个组合、两个市场、两个标的、交易、现价、兑换、参考汇率。 */
suspend fun seedInvest(c: LedgerContainer, prefix: String) {
    val invest = c.invest
    setBase(c.db, "CNY")
    val p1 = okId(invest.createPortfolio("${prefix}组合甲", InvestCurrency.CNY, 60, "red"))
    val p2 = okId(invest.createPortfolio("${prefix}组合乙", InvestCurrency.USD, 40))
    val m1 = okId(invest.createMarket("${prefix}上交所"))
    okId(invest.createMarket("${prefix}纳斯达克"))
    val s1 = okId(invest.createSecurity(p1, "${prefix}ETF", "510300", m1))
    val s2 = okId(invest.createSecurity(p2, "${prefix}基金"))
    savedId(invest.saveTrade(draft(TradeType.BUY, s1, "100", "4", "5", "2026-10-01 10:00")))
    savedId(invest.saveTrade(draft(TradeType.BUY, s2, "10", "100", time = "2026-10-02 10:00")))
    priceId(invest.enterPrice(s1, 410_000_000))
    priceId(invest.enterPrice(s2, 10_100_000_000))
    invest.saveExchange(ExchangeDraft(InvestCurrency.CNY, InvestCurrency.USDT, "700", "100", at("2026-11-01 09:00"), "银行", "假备注"))
    invest.saveCash(CashDraft(CashKind.IN, InvestCurrency.CNY, "1000.5", at("2026-11-02 09:00"), "银行", "假备注"))
    invest.setRate(InvestCurrency.USD, 7_100_000)
}

/** M4 的账本 id。 */
data class M4(val c1: Long, val c2: Long, val i3: Long, val i4: Long) {
    val all get() = listOf(c1, c2, i3, i4)
}

/**
 * 两本收支（生活账本、旅行）和两本投资（A股、港美股）；每张进备份的表在某本里都有行，各本的行 id 重叠。
 * 上次用的是 A股，自动记账目标是旅行，开着应用锁；旅行有自动记账开关、处理过的身份和一条没认出的通知。
 */
suspend fun seedM4(c: AppContainer): M4 {
    val hub = c.hub
    val c2 = created(hub.create(LedgerType.CASHBOOK, "旅行"))
    val i3 = created(hub.create(LedgerType.INVESTMENT, "A股"))
    val i4 = created(hub.create(LedgerType.INVESTMENT, "港美股", baseCurrency = "USD"))

    val a = hub.book(1)
    a.tags.add("假标签")
    addEntry(a, 3000, "假午饭", setOf("假标签"))
    addEntry(a, 800, "假早饭")
    a.settings.setRate(Currency.USD, 7_100_000)
    a.budgets.setTotal(500_000)
    a.budgets.setCategory(a.db.category("餐饮").id, 150_000)
    a.recurring.save(rule(a.db.category("车贷").id, "2027-01-15"))
    a.db.notificationDao().putMerchantRule(MerchantRuleEntity("虚构超市", EntryType.EXPENSE, a.db.category("三餐").id, true))
    a.db.notificationDao().insertPending(
        PendingPaymentEntity(identity = "c1pending0001", type = EntryType.EXPENSE, cents = 1500, merchant = "虚构便利店", occurredAt = UiFixture.now, createdAt = UiFixture.now, source = null),
    )
    a.db.notificationDao().insertSeenIfNew(SeenNotificationEntity("c1pending0001", UiFixture.now, null))

    val b = hub.book(c2)
    addEntry(b, 4500, "假车票")
    b.notifications.setEnabled(true)
    hub.setTarget(c2)
    hub.ingest(payment(1200))
    b.db.notificationDao().insertSeenIfNew(SeenNotificationEntity("c2seen0002", UiFixture.now, null))
    b.db.notificationDao().insertUnrecognized(UnrecognizedNotificationEntity(source = WECHAT, title = "假标题", text = "认不出的假原文", postedAt = UiFixture.now))

    seedInvest(hub.book(i3), "甲")
    seedInvest(hub.book(i4), "乙")

    c.lockSettings.setPin("123456")
    hub.switchTo(i3)
    return M4(1, c2, i3, i4)
}

/** 备份之后把手机改得不一样：改数据、删一本、加一本（本机状态不动）。 */
suspend fun mutate(hub: LedgerHub, m: M4) {
    addEntry(hub.book(1), 99_999, "备份后记的")
    hub.book(m.i3).invest.wipe()
    hub.delete(m.i4)
    hub.create(LedgerType.CASHBOOK, "新账本")
    hub.move(m.c2, 0)
    hub.switchTo(m.c2)
}

/** M4 整机恢复要走过的步骤。 */
val PRE_COMMIT: List<RestoreStage> = listOf(RestoreStage.RowsStaged) +
    (1..4).flatMap { listOf(RestoreStage.FileCreated(it), RestoreStage.LedgerWritten(it)) } +
    RestoreStage.BeforeCommit

fun postCommit(oldCount: Int): List<RestoreStage> =
    listOf(RestoreStage.AfterCommit, RestoreStage.Checkpointed, RestoreStage.Switched) + (1..oldCount).map { RestoreStage.OldDeleted(it) }
