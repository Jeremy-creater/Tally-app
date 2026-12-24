package app.tally.data

import android.content.ContentResolver
import android.content.Context
import android.database.SQLException
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.backup.BackupIssue
import app.tally.core.backup.BackupMerchantRule
import app.tally.core.backup.BackupPendingPayment
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.RowKind
import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.recurring.Frequency
import app.tally.ui.UiFixture
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/** 自动记账的数据遇上备份、恢复、一键清空和删分类。全部假数据。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class BackupV3RepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t = noonOf("2026-12-08")
    private val resolver: ContentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val db = inMemoryDb()
    private val others = mutableListOf<TallyDatabase>()
    private val repo = BackupRepository(db, resolver, clock = { 1L })
    private val auto = NotificationRepository(db) { t + 60_000 }
    private val wipe = WipeRepository(db, { clockAt("2026-12-08") }, UiFixture.zone)

    @After
    fun close() {
        db.close()
        others.forEach { it.close() }
    }

    private fun paid(cents: Long, at: Long = t) = IncomingNotification(
        "com.tencent.mm", "微信支付", "已支付¥${cents / 100}.${(cents % 100).toString().padStart(2, '0')}", at, at,
    )

    private fun paidTo(merchant: String, cents: Long, at: Long = t) = IncomingNotification(
        "com.tencent.mm", "微信支付", "向${merchant}付款¥${cents / 100}.${(cents % 100).toString().padStart(2, '0')}", at, at,
    )

    private val marker = "机密-XYZ"
    private fun unknown(at: Long = t) = IncomingNotification("com.tencent.mm", "微信支付", "零钱余额¥356.20 $marker", at, at)

    private fun TallyDatabase.sql(statement: String) = openHelper.writableDatabase.execSQL(statement)

    private fun TallyDatabase.rows(sql: String): List<List<String?>> =
        openHelper.writableDatabase.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
            }
        }

    private fun TallyDatabase.dump(): Map<String, List<List<String?>>> =
        rows("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0]!! }
            .associateWith { rows("SELECT * FROM `$it`").sortedBy(Any::toString) }

    private fun TallyDatabase.seenIdentities() = rows("SELECT identity FROM seen_notification ORDER BY identity").map { it[0]!! }

    private fun TallyDatabase.linkedSeen() = rows("SELECT identity FROM seen_notification WHERE entryId IS NOT NULL").size

    private suspend fun TallyDatabase.rules() = notificationDao().merchantRules()
    private suspend fun TallyDatabase.pendingRows() = notificationDao().pending()

    private suspend fun trust(merchant: String, category: String = "购物", trusted: Boolean = true) =
        db.sql("INSERT INTO merchant_rule VALUES ('$merchant', 'EXPENSE', ${db.category(category).id}, ${if (trusted) 1 else 0})")

    /** 开着自动记账，有商户设置、待确认、直接入账的一笔和一条没认出的。 */
    private suspend fun seedAuto() {
        auto.setEnabled(true)
        trust("甲超市")
        trust("乙书店", trusted = false)
        assertEquals(IngestResult.AutoEntered, auto.ingest(paidTo("甲超市", 4560)))
        assertEquals(IngestResult.Pending, auto.ingest(paidTo("乙书店", 800)))
        assertEquals(IngestResult.Pending, auto.ingest(paid(1250)))
        assertEquals(IngestResult.Unrecognized, auto.ingest(unknown()))
    }

    private fun BackupSnapshot.timeless() = copy(createdAt = 0)

    // M35-06
    @Test
    fun `restore replaces merchant settings and pending, and ids continue after the restored maximum`(): Unit = runBlocking {
        seedAuto()
        val s = repo.snapshot()
        assertEquals(
            listOf(BackupMerchantRule("乙书店", EntryType.EXPENSE, db.category("购物").id, false), BackupMerchantRule("甲超市", EntryType.EXPENSE, db.category("购物").id, true)),
            s.merchantRules,
        )
        assertEquals(listOf(800L, 1250L), s.pendingPayments.map { it.cents })
        assertEquals(db.pendingRows().map { it.identity }.toSet(), s.pendingPayments.map { it.identity }.toSet())

        trust("丙面馆", "餐饮")
        for (i in 1..5) auto.ingest(paid(100L + i, t + i))
        assertEquals(RestoreResult.Ok, repo.restore(s))
        val once = repo.snapshot()
        assertEquals(s.timeless(), once.timeless())
        assertEquals(RestoreResult.Ok, repo.restore(s))
        assertEquals(once.timeless(), repo.snapshot().timeless())

        auto.ingest(paid(7777, t + 100))
        assertEquals(s.pendingPayments.maxOf { it.id } + 1, db.pendingRows().single { it.cents == 7777L }.id)
    }

    // M35-06
    @Test
    fun `any set of merchant settings and pending comes back exactly from the file`(): Unit = runBlocking {
        val base = repo.snapshot()
        val expense = base.categories.filter { it.type == EntryType.EXPENSE }
        val income = base.categories.filter { it.type == EntryType.INCOME }
        checkAll(PropTestConfig(iterations = 25), Arb.list(Arb.int(0..11), 0..6), Arb.list(Arb.int(0..30), 0..6)) { r, p ->
            val rules = r.distinct().map { n ->
                val cat = if (n % 2 == 0) expense[n % expense.size] else income[n % income.size]
                BackupMerchantRule("shop${n.toString().padStart(2, '0')}", cat.type, cat.id, cat.type == EntryType.EXPENSE && n % 4 == 0)
            }.sortedBy { it.merchant }
            val pending = p.distinct().sorted().map { n ->
                BackupPendingPayment(n + 1L, "id-$n", EntryType.entries[n % 2], n + 1L, if (n % 3 == 0) "" else "m$n", t + n, t + 2 * n)
            }
            val s = base.copy(merchantRules = rules, pendingPayments = pending)
            val file = BackupCodec.decode(BackupCodec.encode(s)) as BackupDecodeResult.Ok
            assertEquals(RestoreResult.Ok, repo.restore(file.snapshot))
            assertEquals(s.timeless(), repo.snapshot().timeless())
        }
    }

    // M35-07
    @Test
    fun `an old backup empties merchant settings and pending but keeps this phone's list, switch and history`(): Unit = runBlocking {
        for (sample in listOf("v1-sample.json", "v2-sample.json")) {
            val target = inMemoryDb().also { others += it }
            val a = NotificationRepository(target) { t }
            a.setEnabled(true)
            a.ingest(paidTo("乙书店", 800))
            a.ingest(paid(1250))
            a.ingest(unknown())
            val id = a.pending().first().id
            a.confirm(id, Confirmation(target.category("三餐").id, 900, "", false))
            val unrecognized = target.rows("SELECT * FROM unrecognized_notification")
            val seen = target.seenIdentities()

            val text = File("../core/src/test/resources/backup/$sample").readText(Charsets.UTF_8)
            val snapshot = (BackupCodec.decode(text) as BackupDecodeResult.Ok).snapshot
            assertEquals(RestoreResult.Ok, BackupRepository(target, resolver).restore(snapshot))

            assertEquals(sample, 0, target.rules().size)
            assertEquals(sample, 0, target.pendingRows().size)
            assertEquals(sample, unrecognized, target.rows("SELECT * FROM unrecognized_notification"))
            assertEquals(sample, seen, target.seenIdentities())
            assertTrue(sample, a.isEnabled())
            assertEquals(sample, IngestResult.AlreadySeen, a.ingest(paidTo("乙书店", 800)))
            assertEquals(sample, IngestResult.AlreadySeen, a.ingest(paid(1250)))
            assertEquals(sample, IngestResult.AlreadySeen, a.ingest(unknown()))
        }
    }

    // M35-08
    @Test
    fun `every rejected or failed restore changes nothing`(): Unit = runBlocking {
        seedAuto()
        val good = repo.snapshot()
        val before = db.dump()
        assertEquals(2, good.merchantRules.size)
        assertEquals(2, good.pendingPayments.size)
        val shop = good.merchantRules.first()
        val first = good.pendingPayments.first()
        val salary = db.category("工资").id
        fun rules(vararg r: BackupMerchantRule) = good.copy(merchantRules = r.toList())
        fun pending(vararg p: BackupPendingPayment) = good.copy(pendingPayments = p.toList())
        val cases = listOf(
            rules(shop.copy(categoryId = 999_999)) to BackupIssue.DanglingMerchantCategory(shop.merchant),
            rules(shop.copy(categoryId = salary)) to BackupIssue.MerchantTypeMismatch(shop.merchant),
            rules(shop.copy(type = EntryType.INCOME, categoryId = salary, trusted = true)) to BackupIssue.TrustedIncomeMerchant(shop.merchant),
            rules(shop.copy(merchant = " ")) to BackupIssue.BlankMerchant(shop.categoryId),
            rules(shop, shop) to BackupIssue.DuplicateMerchantRule(shop.merchant, shop.type),
            pending(first, first.copy(identity = "x")) to BackupIssue.DuplicateId(RowKind.PENDING, first.id),
            pending(first.copy(id = 0)) to BackupIssue.InvalidId(RowKind.PENDING, 0),
            pending(first, first.copy(id = 99)) to BackupIssue.DuplicatePendingIdentity(99),
            pending(first.copy(identity = "")) to BackupIssue.BlankPendingIdentity(first.id),
            pending(first.copy(cents = 0)) to BackupIssue.InvalidPendingAmount(first.id),
            pending(first.copy(cents = 1_000_000_001)) to BackupIssue.InvalidPendingAmount(first.id),
            pending(first.copy(occurredAt = -1)) to BackupIssue.InvalidPendingTime(first.id),
        )
        for ((bad, issue) in cases) {
            assertEquals("$issue", RestoreResult.Invalid(issue), repo.restore(bad))
            assertEquals("$issue", before, db.dump())
        }

        assertEquals("the seeded auto entry is linked", 1, db.linkedSeen())
        db.sql("CREATE TRIGGER boom BEFORE INSERT ON pending_payment BEGIN SELECT RAISE(ABORT, 'boom'); END")
        assertEquals(RestoreResult.Failed, repo.restore(good))
        db.sql("DROP TRIGGER boom")
        assertEquals(before, db.dump())
    }

    // M35-09
    @Test
    fun `restored pending items are not duplicated by a redelivery and stay gone once ignored`(): Unit = runBlocking {
        seedAuto()
        val file = repo.snapshot()
        val fresh = inMemoryDb().also { others += it }
        val a = NotificationRepository(fresh) { t }
        a.setEnabled(true)
        assertEquals(RestoreResult.Ok, BackupRepository(fresh, resolver).restore(file))

        assertEquals(IngestResult.AlreadySeen, a.ingest(paid(1250)))
        assertEquals(1, fresh.pendingRows().count { it.cents == 1250L })
        assertTrue(a.ignore(a.pending().single { it.cents == 1250L }.id))
        assertEquals(IngestResult.AlreadySeen, a.ingest(paid(1250)))
        assertEquals(0, fresh.pendingRows().count { it.cents == 1250L })
    }

    // M35-09
    @Test
    fun `the switch is neither exported nor imported`(): Unit = runBlocking {
        val plain = repo.snapshot()
        auto.setEnabled(true)
        assertTrue(repo.snapshot().settings.keys.none { it.startsWith("auto.") })
        assertEquals(RestoreResult.Ok, repo.restore(plain))
        assertTrue("stays on", auto.isEnabled())

        val planted = plain.copy(settings = plain.settings + ("auto.enabled" to "true") + ("auto.other" to "1"))
        auto.setEnabled(false)
        assertEquals(RestoreResult.Ok, repo.restore(planted))
        assertFalse("stays off", auto.isEnabled())
        db.sql("DELETE FROM setting WHERE `key` = 'auto.enabled'")
        assertEquals(RestoreResult.Ok, repo.restore(planted))
        assertNull(db.settingDao().get("auto.enabled"))
        assertNull(db.settingDao().get("auto.other"))
    }

    // M35-10
    @Test
    fun `after a restore no seen record points at an entry, so a reused id is not mistaken`(): Unit = runBlocking {
        seedAuto()
        val autoEntry = db.entryDao().getAll().single()
        val file = repo.snapshot().let { s ->
            s.copy(entries = s.entries.map { it.copy(note = "手动记的", cnyCents = 3300, originalCents = 3300, occurredAt = t + 1000) })
        }
        assertEquals(RestoreResult.Ok, repo.restore(file))
        assertEquals(autoEntry.id, db.entryDao().getAll().single().id)
        assertEquals(0, db.linkedSeen())

        auto.ingest(paid(3300, t + 2000))
        assertTrue(auto.pending().single { it.cents == 3300L }.possibleDuplicate)
    }

    // M35-11
    @Test
    fun `the written file holds no unrecognized text and no switch`(): Unit = runBlocking {
        seedAuto()
        val file = tmp.newFile("out.json")
        repo.writeTo(Uri.fromFile(file))
        val text = file.readText()
        assertTrue(text.contains("甲超市"))
        assertFalse(text.contains(marker))
        assertFalse(text.contains("356.20"))
        assertFalse(text.contains("auto."))
    }

    // M35-12
    @Test
    fun `wipe removes entries, pending and unrecognized, keeps settings and handled history, and twice equals once`(): Unit = runBlocking {
        seedAuto()
        val confirmed = paid(2000, t + 10)
        val ignored = paid(3000, t + 20)
        auto.ingest(confirmed)
        auto.confirm(auto.pending().single { it.cents == 2000L }.id, Confirmation(db.category("三餐").id, 2000, "", false))
        auto.ingest(ignored)
        auto.ignore(auto.pending().single { it.cents == 3000L }.id)
        val deletedUnknown = unknown(t + 30)
        auto.ingest(deletedUnknown)
        auto.deleteUnrecognized(auto.unrecognized().first().id)
        BudgetRepository(db).setTotal(500_000)
        db.insertRule("2026-11-15")
        db.settingDao().put("lock.enabled", "true")
        val before = db.dump()
        val kept = listOf("merchant_rule", "category", "category_budget", "setting")

        wipe.clearEntries()

        val after = db.dump()
        for (table in listOf("entry", "entry_tag", "pending_payment", "unrecognized_notification")) {
            assertEquals(table, 0, after.getValue(table).size)
        }
        for (table in kept) assertEquals(table, before.getValue(table), after.getValue(table))
        assertEquals(before.getValue("recurring_rule").size, after.getValue("recurring_rule").size)
        assertEquals(before.getValue("seen_notification").map { it[0] }, after.getValue("seen_notification").map { it[0] })
        assertTrue(auto.isEnabled())

        wipe.clearEntries()
        assertEquals(after, db.dump())

        val handled = listOf(confirmed, ignored, deletedUnknown, paid(1250), paidTo("甲超市", 4560), paidTo("乙书店", 800), unknown())
        for (n in handled) assertEquals(n.text, IngestResult.AlreadySeen, auto.ingest(n))
        assertEquals(after, db.dump())

        db.entryDao().insert(cnyEntry(db.category("三餐").id, 999).copy(occurredAt = t))
        auto.ingest(paid(999, t + 1))
        assertTrue(auto.pending().single().possibleDuplicate)
    }

    // M35-13
    @Test
    fun `a wipe that fails part way changes nothing`(): Unit = runBlocking {
        seedAuto()
        db.insertRule("2026-11-15")
        val before = db.dump()
        db.sql("CREATE TRIGGER boom BEFORE DELETE ON unrecognized_notification BEGIN SELECT RAISE(ABORT, 'boom'); END")
        var failed = false
        try {
            wipe.clearEntries()
        } catch (e: SQLException) {
            failed = true
        }
        assertTrue(failed)
        db.sql("DROP TRIGGER boom")
        assertEquals(before, db.dump())
    }

    // M35-14
    @Test
    fun `deleting categories never leaves a merchant setting pointing nowhere`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 20), Arb.list(Arb.int(0..399), 1..25)) { ops ->
            val d = inMemoryDb()
            try {
                val categories = CategoryRepository(d)
                val usedByEntry = d.category("三餐").id
                d.entryDao().insert(cnyEntry(usedByEntry))
                d.insertRule("2026-11-15", category = "打车")
                var merchant = 0
                for (op in ops) {
                    val all = categories.all().filter { it.type == EntryType.EXPENSE }
                    val target = all[(op / 4) % all.size]
                    when (op % 4) {
                        0, 1 -> d.sql("INSERT INTO merchant_rule VALUES ('m${merchant++}', 'EXPENSE', ${target.id}, ${op % 2})")
                        2 -> categories.setHidden(target.id, true)
                        else -> {
                            val gone = all.filter { it.id == target.id || it.parentId == target.id }.map { it.id }.toSet()
                            val before = d.rules()
                            val result = categories.delete(target.id)
                            val expected = if (result is CategoryResult.Ok) before.filterNot { it.categoryId in gone } else before
                            assertEquals(expected, d.rules())
                        }
                    }
                    val ids = categories.all().map { it.id }.toSet()
                    assertTrue(d.rules().all { it.categoryId in ids })
                }
            } finally {
                d.close()
            }
        }
    }

    // 备份检查不许拒绝这个 App 自己写得出来的内容
    @Test
    fun `a merchant made only of spaces is not remembered, so the backup still restores`(): Unit = runBlocking {
        auto.setEnabled(true)
        auto.ingest(paidTo("   ", 500))
        val item = auto.pending().single()
        assertFalse(item.canTrust)
        assertTrue(auto.confirm(item.id, Confirmation(db.category("三餐").id, 500, "", true)) is ConfirmResult.Ok)
        assertEquals(0, db.rules().size)
        assertEquals(RestoreResult.Ok, repo.restore(repo.snapshot()))
    }
}
