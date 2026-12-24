package app.tally.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupCodec
import app.tally.core.backup.BackupDecodeResult
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.core.notify.EntrySource.ALIPAY
import app.tally.core.notify.EntrySource.WECHAT
import app.tally.ui.UiFixture
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/** 账目的来源（微信 / 支付宝）：记下时定好，之后确认、修改、整理分类标签、备份恢复都不变。全部假数据。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class EntrySourceRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t = noonOf("2026-12-08")
    private val resolver: ContentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val opened = mutableListOf<TallyDatabase>()

    @After
    fun close() = opened.forEach { it.close() }

    private fun freshDb(): TallyDatabase = inMemoryDb().also { opened += it }

    private suspend fun auto(db: TallyDatabase) = NotificationRepository(db) { t + 60_000 }.also { it.setEnabled(true) }

    private fun yuan(cents: Long) = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"

    private fun wxPaid(merchant: String, cents: Long) =
        IncomingNotification("com.tencent.mm", "微信支付", "向${merchant}付款¥${yuan(cents)}", t, t)

    private fun aliPaid(merchant: String, cents: Long) =
        IncomingNotification("com.eg.android.AlipayGphone", "支付宝", "你向${merchant}付款${yuan(cents)}元", t, t)

    private fun aliIncome(cents: Long) =
        IncomingNotification("com.eg.android.AlipayGphone", "支付宝", "支付宝成功收款${yuan(cents)}元", t, t)

    private fun TallyDatabase.rows(sql: String): List<List<String?>> =
        openHelper.writableDatabase.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
            }
        }

    /** (金额, 来源)，按金额排；测试里金额各不相同。 */
    private suspend fun TallyDatabase.entrySources() = entryDao().getAll().map { it.cnyCents to it.source }.sortedBy { it.first }

    private suspend fun TallyDatabase.pendingSources() = notificationDao().pending().map { it.cents to it.source }.sortedBy { it.first }

    private suspend fun TallyDatabase.sourceOf(id: Long): EntrySource? = requireNotNull(entryDao().getById(id)).source

    private suspend fun TallyDatabase.trust(merchant: String) =
        sql("INSERT INTO merchant_rule VALUES ('$merchant', 'EXPENSE', ${category("购物").id}, 1)")

    private suspend fun TallyDatabase.manual(cents: Long, category: String = "三餐", tags: Set<String> = emptySet()) =
        EntryRepository(this) { t }.add(
            ValidEntry(EntryType.EXPENSE, cents, Currency.CNY, cents, 1_000_000, category(category).id, t, "", tags),
        )

    private suspend fun TallyDatabase.sourced(cents: Long, source: EntrySource?, category: String = "三餐"): Long =
        entryDao().insert(cnyEntry(category(category).id, cents).copy(occurredAt = t, source = source))

    // M41-05
    @Test
    fun `waiting payments carry the app they came from, income included`(): Unit = runBlocking {
        val db = freshDb()
        val repo = auto(db)
        assertEquals(IngestResult.Pending, repo.ingest(wxPaid("星星便利店", 800)))
        assertEquals(IngestResult.Pending, repo.ingest(aliIncome(1200)))
        assertEquals(listOf(800L to WECHAT, 1200L to ALIPAY), db.pendingSources())
        assertEquals(listOf(listOf("WECHAT"), listOf("ALIPAY")), db.rows("SELECT source FROM pending_payment ORDER BY cents"))
    }

    // M41-05
    @Test
    fun `directly entered payments carry the app they came from`(): Unit = runBlocking {
        val db = freshDb()
        val repo = auto(db)
        db.trust("虚构超市")
        db.trust("虚构书店")
        assertEquals(IngestResult.AutoEntered, repo.ingest(wxPaid("虚构超市", 4560)))
        assertEquals(IngestResult.AutoEntered, repo.ingest(aliPaid("虚构书店", 9900)))
        assertEquals(listOf(4560L to WECHAT, 9900L to ALIPAY), db.entrySources())
        assertEquals(listOf(listOf("WECHAT"), listOf("ALIPAY")), db.rows("SELECT source FROM entry ORDER BY cnyCents"))
    }

    // M41-06
    @Test
    fun `confirming copies the waiting payment's source whatever else is changed`(): Unit = runBlocking {
        val db = freshDb()
        val repo = auto(db)
        repo.ingest(wxPaid("星星便利店", 800))
        repo.ingest(aliPaid("虚构书店", 900))
        db.sql(
            "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt) " +
                "VALUES ('old', 'EXPENSE', 700, '虚构旧店', $t, $t)",
        )
        val other = db.category("购物").id
        val ids = db.notificationDao().pending().associate { it.cents to it.id }
        for ((from, to) in listOf(800L to 1800L, 900L to 1900L, 700L to 1700L)) {
            val result = repo.confirm(ids.getValue(from), Confirmation(other, to, "改过的备注", trust = true))
            assertTrue("$result", result is ConfirmResult.Ok)
        }
        assertEquals(listOf(1700L to null, 1800L to WECHAT, 1900L to ALIPAY), db.entrySources())
    }

    // M41-07
    @Test
    fun `manual and recurring entries have no source even right after notifications`(): Unit = runBlocking {
        val db = freshDb()
        val repo = auto(db)
        db.trust("虚构超市")
        db.trust("虚构书店")
        repo.ingest(wxPaid("虚构超市", 4560))
        repo.ingest(aliPaid("虚构书店", 9900))
        db.manual(111)
        db.insertRule(start = "2026-12-08", cents = 222)
        assertEquals(1, RecurringRepository(db, { t }, UiFixture.zone).runCatchUp().generated)
        assertEquals(listOf(111L to null, 222L to null, 4560L to WECHAT, 9900L to ALIPAY), db.entrySources())
    }

    private data class Edit(val cents: Int, val usd: Boolean, val category: Int, val income: Boolean, val days: Int, val note: String, val tags: Int, val same: Boolean)

    // M41-08
    @Test
    fun `no sequence of edits changes an entry's source`(): Unit = runBlocking {
        val db = freshDb()
        val entries = EntryRepository(db) { t }
        val expense = listOf(db.category("三餐").id, db.category("购物").id)
        val income = listOf(db.category("工资").id, db.category("副业").id)
        val tagSets = listOf(emptySet(), setOf("旅行"), setOf("旅行", "日本"))
        val edit = io.kotest.property.arbitrary.arbitrary { rs ->
            val r = rs.random
            Edit(
                r.nextInt(1, 100_000), r.nextBoolean(), r.nextInt(2), r.nextBoolean(), r.nextInt(-40, 40),
                listOf("", "午饭", "虚构超市").random(r), r.nextInt(3), r.nextInt(4) == 0,
            )
        }
        val bystanders = listOf(db.sourced(1, WECHAT), db.sourced(2, ALIPAY), db.sourced(3, null))
        checkAll(PropTestConfig(iterations = 30), Arb.element(WECHAT, ALIPAY, null), Arb.list(edit, 1..5)) { start, edits ->
            val id = db.sourced(5000, start)
            for (e in edits) {
                val old = requireNotNull(entries.getById(id)).entry
                val next = if (e.same) {
                    old
                } else {
                    val cents = e.cents.toLong()
                    ValidEntry(
                        if (e.income) EntryType.INCOME else EntryType.EXPENSE,
                        if (e.usd) cents * 7 else cents,
                        if (e.usd) Currency.USD else Currency.CNY,
                        cents,
                        if (e.usd) 7_000_000 else 1_000_000,
                        (if (e.income) income else expense)[e.category],
                        t + e.days * 86_400_000L,
                        e.note,
                        tagSets[e.tags],
                    )
                }
                entries.update(id, next)
                assertEquals(next, requireNotNull(entries.getById(id)).entry)
                assertEquals("after $e", start, db.sourceOf(id))
            }
            assertEquals(listOf(WECHAT, ALIPAY, null), bystanders.map { db.sourceOf(it) })
            entries.delete(id)
        }
    }

    // M41-09
    @Test
    fun `managing categories and tags leaves every source alone`(): Unit = runBlocking {
        val db = freshDb()
        val categories = CategoryRepository(db)
        val tags = TagRepository(db)
        val ids = listOf(db.sourced(1, WECHAT), db.sourced(2, ALIPAY), db.sourced(3, null))
        val tagId = (tags.getOrCreate("旅行") as TagIdResult.Ok).id
        for (id in ids) db.sql("INSERT INTO entry_tag VALUES ($id, $tagId)")
        val meals = db.category("三餐")
        val food = requireNotNull(meals.parentId)

        categories.rename(meals.id, "正餐")
        categories.rename(food, "吃喝")
        categories.move(meals.id, 2)
        categories.move(food, 3)
        categories.setHidden(meals.id, true)
        categories.setHidden(food, true)
        assertEquals(CategoryResult.InUse, categories.delete(meals.id))
        assertEquals(CategoryResult.InUse, categories.delete(food))
        assertTrue(categories.delete(db.category("学习").id) is CategoryResult.Ok)
        tags.rename(tagId, "出行")
        tags.add("日本")
        tags.delete(tagId)

        assertEquals(listOf(WECHAT, ALIPAY, null), ids.map { db.sourceOf(it) })
    }

    private suspend fun seedMixed(db: TallyDatabase) {
        val repo = auto(db)
        db.trust("虚构超市")
        db.trust("虚构书店")
        assertEquals(IngestResult.AutoEntered, repo.ingest(wxPaid("虚构超市", 4560)))
        assertEquals(IngestResult.AutoEntered, repo.ingest(aliPaid("虚构书店", 9900)))
        db.manual(111, tags = setOf("旅行"))
        assertEquals(IngestResult.Pending, repo.ingest(wxPaid("星星便利店", 800)))
        assertEquals(IngestResult.Pending, repo.ingest(aliIncome(1200)))
        db.sql(
            "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt) " +
                "VALUES ('old', 'EXPENSE', 700, '虚构旧店', $t, $t)",
        )
    }

    private fun backups(db: TallyDatabase) = BackupRepository(db, resolver, clock = { 1L })

    private suspend fun backupFile(db: TallyDatabase): File = tmp.newFile().also { backups(db).writeTo(Uri.fromFile(it)) }

    private suspend fun read(db: TallyDatabase, file: File) =
        (backups(db).readFrom(Uri.fromFile(file)) as BackupDecodeResult.Ok).snapshot

    // M41-16
    @Test
    fun `backup and restore keep every source, and restored rows keep it through confirm and edit`(): Unit = runBlocking {
        val db = freshDb()
        seedMixed(db)
        val entries = db.entryDao().getAll()
        val pending = db.notificationDao().pending()
        val file = backupFile(db)

        val target = freshDb()
        target.sourced(5, ALIPAY)
        assertEquals(RestoreResult.Ok, backups(target).restore(read(target, file)))
        assertEquals(entries, target.entryDao().getAll())
        assertEquals(pending, target.notificationDao().pending())
        assertEquals(listOf(111L to null, 4560L to WECHAT, 9900L to ALIPAY), target.entrySources())
        assertEquals(listOf(700L to null, 800L to WECHAT, 1200L to ALIPAY), target.pendingSources())

        val repo = auto(target)
        val expense = target.category("三餐").id
        val income = target.category("工资").id
        for (p in target.notificationDao().pending()) {
            val category = if (p.type == EntryType.INCOME) income else expense
            val done = repo.confirm(p.id, Confirmation(category, p.cents, "", trust = false)) as ConfirmResult.Ok
            assertEquals(p.source, target.sourceOf(done.entryId))
        }
        val restored = target.entryDao().getAll().single { it.cnyCents == 4560L }.id
        val old = requireNotNull(EntryRepository(target).getById(restored)).entry
        EntryRepository(target).update(restored, old.copy(note = "改过"))
        assertEquals(WECHAT, target.sourceOf(restored))
    }

    // M41-17
    @Test
    fun `restoring an older file over sourced rows with the same ids leaves no source`(): Unit = runBlocking {
        val db = freshDb()
        seedMixed(db)
        val v3 = JSONObject(BackupCodec.encode(backups(db).snapshot())).put("formatVersion", 3)
        for (list in listOf("entries", "pendingPayments")) {
            val rows = v3.getJSONArray(list)
            for (i in 0 until rows.length()) rows.getJSONObject(i).remove("source")
        }
        val file = tmp.newFile().also { it.writeText(v3.toString()) }
        val ids = db.entryDao().getAll().map { it.id }
        assertEquals(listOf(111L to null, 4560L to WECHAT, 9900L to ALIPAY), db.entrySources())

        assertEquals(RestoreResult.Ok, backups(db).restore(read(db, file)))
        assertEquals(ids, db.entryDao().getAll().map { it.id })
        assertEquals(listOf(111L to null, 4560L to null, 9900L to null), db.entrySources())
        assertEquals(listOf(700L to null, 800L to null, 1200L to null), db.pendingSources())
    }

    // M41-18
    @Test
    fun `the exported CSV is byte for byte the same with and without sources`(): Unit = runBlocking {
        suspend fun export(sources: List<EntrySource?>): ByteArray {
            val db = freshDb()
            sources.forEachIndexed { i, source -> db.sourced(100L + i, source) }
            assertEquals(sources, db.entryDao().getAll().map { it.source })
            val file = tmp.newFile()
            assertEquals(sources.size, ExportRepository(db, resolver, UiFixture.zone).export(Uri.fromFile(file), null))
            return file.readBytes()
        }
        assertArrayEquals(export(listOf(null, null, null)), export(listOf(WECHAT, ALIPAY, null)))
    }
}
