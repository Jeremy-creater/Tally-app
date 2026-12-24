package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.BackupValidation
import app.tally.core.backup.BackupValidator
import app.tally.core.entry.EntryType
import app.tally.core.notify.EntrySource
import app.tally.data.entity.PendingPaymentEntity
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 读屏记账的读写（PRD F10-17～F10-25）。全部假数据。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class ScreenIngestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val fileName = "screen-ingest-test.db"
    private val opened = mutableListOf<TallyDatabase>()

    private val t = noonOf("2026-03-10")
    private var now = t

    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"
    private val taobao = "com.taobao.taobao"
    private val shop = "示例咖啡"
    private val recentKey = "auto.screen.recent"
    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(fileName)
    }

    private fun freshDb(): TallyDatabase = inMemoryDb().also { opened += it }

    private fun repo(db: TallyDatabase) = NotificationRepository(db) { now }

    /** 读屏开着（开启时间是 T 前两天），通知开关按 [notify]。 */
    private suspend fun on(db: TallyDatabase = freshDb(), notify: Boolean = true): Pair<TallyDatabase, NotificationRepository> {
        val repo = repo(db)
        val at = now
        now = t - 2 * day
        repo.setScreenEnabled(true)
        if (notify) repo.setEnabled(true)
        now = at
        return db to repo
    }

    private fun stamp(millis: Long) =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(Instant.ofEpochMilli(millis).atZone(zone))

    private fun yuan(cents: Long) = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"

    private fun detail(cents: Long = 1250, at: Long = t, merchant: String = shop, sign: String = "-") =
        listOf("账单详情", merchant, "$sign${yuan(cents)}", "交易成功", "支付时间", stamp(at))

    private fun success(cents: Long = 1250, merchant: String = "") =
        listOfNotNull("支付成功", merchant.ifEmpty { null }, "¥${yuan(cents)}")

    private val oddPage = listOf("支付成功", "¥12.50", "优惠 ¥2.00", "余额 8,888.00", "张三 138****0000")

    private fun note(cents: Long = 1250, at: Long = t, merchant: String = "") = IncomingNotification(
        wechat,
        "微信支付",
        if (merchant.isEmpty()) "已支付¥${yuan(cents)}" else "向${merchant}付款¥${yuan(cents)}",
        whenMillis = at,
        postTime = at,
    )

    private fun unknownNote() = IncomingNotification(wechat, "微信支付", "零钱余额¥356.20", whenMillis = t, postTime = t)

    /** 默认和 [note] 同一个应用：微信和支付宝之间不配对（F10-26）。 */
    private suspend fun NotificationRepository.screen(nodes: List<String>, pkg: String = wechat) =
        ingestScreen(pkg, nodes, zone)

    private suspend fun TallyDatabase.trust(merchant: String = shop, category: String = "购物", trusted: Boolean = true) =
        sql("INSERT INTO merchant_rule VALUES ('$merchant', 'EXPENSE', ${category(category).id}, ${if (trusted) 1 else 0})")

    private suspend fun TallyDatabase.pendingRows(): List<PendingPaymentEntity> = notificationDao().pending()
    private suspend fun TallyDatabase.entries() = entryDao().getAll()
    private suspend fun TallyDatabase.total() = pendingRows().size + entries().size
    private suspend fun TallyDatabase.recent() = settingDao().get(recentKey)
    private suspend fun TallyDatabase.settingKeys() = settingDao().all().map { it.key }.toSet()

    private fun TallyDatabase.rows(sql: String): List<List<String?>> =
        openHelper.writableDatabase.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
            }
        }

    private fun TallyDatabase.dump(): Map<String, List<List<String?>>> =
        rows("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0]!! }
            .associateWith { rows("SELECT * FROM `$it`").sortedBy(Any::toString) }

    // W3-01
    @Test
    fun `the screen switch is off by default, stores nothing while off and works without the notification switch`(): Unit =
        runBlocking {
            val db = freshDb()
            val repo = repo(db)
            repo.setEnabled(true)
            assertFalse(repo.isScreenEnabled())
            val pages = listOf(detail(), success(3000), oddPage)
            val before = db.dump()
            for (p in pages) assertEquals(IngestResult.Off, repo.screen(p))
            assertEquals(before, db.dump())

            repo.setEnabled(false)
            repo.setScreenEnabled(true)
            assertTrue(repo.isScreenEnabled())
            assertFalse(repo.isEnabled())
            assertEquals(
                listOf(IngestResult.Pending, IngestResult.Pending, IngestResult.Unrecognized),
                listOf(repo.screen(detail()), repo.screen(success(3000)), repo.screen(oddPage)),
            )
            assertEquals(2, db.pendingRows().size)
        }

    // W3-02
    @Test
    fun `saving an already-on screen switch keeps its time, turning it on again records a new one`(): Unit = runBlocking {
        val db = freshDb()
        val repo = repo(db)
        assertNull(repo.screenEnabledAt())
        repo.setScreenEnabled(true)
        now = t + hour
        repo.setScreenEnabled(true)
        assertEquals(t, repo.screenEnabledAt())
        repo.setScreenEnabled(false)
        now = t + 2 * hour
        repo.setScreenEnabled(true)
        assertEquals(t + 2 * hour, repo.screenEnabledAt())
    }

    // W3-03
    @Test
    fun `a bill page waits with amount, guessed category, merchant and the page's time`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust(category = "三餐", trusted = false)
        now = t + hour
        assertEquals(IngestResult.Pending, repo.screen(detail(1250, t), alipay))
        assertEquals(IngestResult.Pending, repo.screen(detail(1300, t), wechat))
        assertEquals(IngestResult.Pending, repo.screen(detail(1400, t, sign = "+"), taobao))
        val rows = db.pendingRows().sortedBy { it.cents }
        assertEquals(listOf(EntrySource.ALIPAY, EntrySource.WECHAT, null), rows.map { it.source })
        assertEquals(listOf(EntryType.EXPENSE, EntryType.EXPENSE, EntryType.INCOME), rows.map { it.type })
        assertEquals(List(3) { t }, rows.map { it.occurredAt })
        assertEquals(List(3) { shop }, rows.map { it.merchant })
        assertTrue(rows.all { it.identity.isNotBlank() })
        assertEquals(3, rows.map { it.identity }.toSet().size)
        assertEquals(db.category("三餐").id, repo.pending().single { it.cents == 1250L }.categoryId)
    }

    // W3-04
    @Test
    fun `only a trusted expense that was not recorded by hand is entered directly`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust()
        assertEquals(IngestResult.AutoEntered, repo.screen(detail(1250), alipay))
        val entry = db.entries().single()
        assertEquals(
            listOf(1250L, db.category("购物").id, shop, EntrySource.ALIPAY, t),
            listOf(entry.cnyCents, entry.categoryId, entry.note, entry.source, entry.occurredAt),
        )
        assertEquals(IngestResult.Pending, repo.screen(detail(2000, sign = "+")))
        db.entryDao().insert(cnyEntry(db.category("三餐").id, 3000).copy(occurredAt = t + 5 * minute))
        assertEquals(IngestResult.Pending, repo.screen(detail(3000)))
        assertEquals(2, db.entries().size)
        assertEquals(setOf(2000L, 3000L), db.pendingRows().map { it.cents }.toSet())
    }

    // W3-05, G7
    @Test
    fun `an unrecognized success page is kept once with only the payment lines, at most twenty`(): Unit = runBlocking {
        val (db, repo) = on()
        assertEquals(IngestResult.Unrecognized, repo.screen(oddPage, alipay))
        now += minute
        assertEquals(IngestResult.AlreadySeen, repo.screen(oddPage, alipay))
        assertEquals(IngestResult.AlreadySeen, repo.screen(oddPage, alipay))
        val kept = repo.unrecognized().single()
        assertEquals(
            listOf(alipay, "付款页面", "支付成功\n¥12.50\n优惠 ¥2.00", t),
            listOf(kept.source, kept.title, kept.text, kept.postedAt),
        )
        repo.deleteUnrecognized(kept.id)
        assertEquals("a deleted sample does not come back", IngestResult.AlreadySeen, repo.screen(oddPage, alipay))
        assertEquals(0, repo.unrecognized().size)

        for (i in 1..21) {
            now += 1
            assertEquals(IngestResult.Unrecognized, repo.screen(listOf("支付成功", "¥$i.00", "优惠 ¥2.00")))
        }
        val texts = repo.unrecognized().map { it.text }
        assertEquals(20, texts.size)
        assertFalse(texts.any { "¥1.00\n" in it })
        assertTrue(texts.any { "¥21.00" in it })
    }

    // W3-06
    @Test
    fun `pages that are not payments leave every table unchanged`(): Unit = runBlocking {
        val (db, repo) = on()
        val before = db.dump()
        val chat = listOf("张三", "支付成功 ¥5", "发送")
        val list = listOf("账单", "甲", "-1.00", "乙", "-2.00")
        assertEquals(IngestResult.Discarded, repo.screen(chat, wechat))
        assertEquals(IngestResult.Discarded, repo.screen(list))
        assertEquals(IngestResult.Discarded, repo.screen(detail(), "com.example.bank"))
        assertEquals(before, db.dump())
    }

    // W3-07
    @Test
    fun `a notification and the screen report one payment once, in either order`(): Unit = runBlocking {
        val n: suspend (NotificationRepository) -> Unit = { it.ingest(note(merchant = shop)) }
        val sp: suspend (NotificationRepository) -> Unit = { it.screen(success(merchant = shop)) }
        val dp: suspend (NotificationRepository) -> Unit = { it.screen(detail()) }
        val orders = listOf(listOf(n, sp), listOf(sp, n), listOf(n, dp), listOf(dp, n), listOf(sp, dp, n))
        for ((index, order) in orders.withIndex()) {
            for (trusted in listOf(false, true)) {
                now = t
                val (db, repo) = on()
                if (trusted) db.trust()
                for (step in order) {
                    step(repo)
                    now += minute
                }
                assertEquals("order $index trusted=$trusted", 1, db.total())
                assertEquals("order $index trusted=$trusted", if (trusted) 1 else 0, db.entries().size)
            }
        }
    }

    // W3-08
    @Test
    fun `an identical success page later the same day only waits, the next day it enters again`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust()
        val page = success(merchant = shop)
        assertEquals(IngestResult.AutoEntered, repo.screen(page))
        now = t + hour
        assertEquals(IngestResult.Pending, repo.screen(page))
        now = t + day
        assertEquals(IngestResult.AutoEntered, repo.screen(page))
        assertEquals(2, db.entries().size)
        assertEquals(1, db.pendingRows().size)
    }

    // M-01 持久化：同一页滑动窗口
    @Test
    fun `a success page that stays on screen is one payment however long it stays`(): Unit = runBlocking {
        val (db, repo) = on()
        assertEquals(IngestResult.Pending, repo.screen(success()))
        for (at in listOf(110L, 220L, 340L)) {
            now = t + at * 1000
            assertEquals(IngestResult.AlreadySeen, repo.screen(success()))
        }
        assertEquals(1, db.total())
    }

    // W3-09
    @Test
    fun `a later sighting fills a missing merchant on the waiting row only`(): Unit = runBlocking {
        val (db, repo) = on()
        assertEquals(IngestResult.Pending, repo.screen(success()))
        val identity = db.pendingRows().single().identity
        now = t + minute
        assertEquals(IngestResult.Updated, repo.screen(detail()))
        val row = db.pendingRows().single()
        assertEquals(listOf(shop, identity, t), listOf(row.merchant, row.identity, row.occurredAt))
        assertEquals(IngestResult.AlreadySeen, repo.ingest(note(merchant = "另一家店")))
        assertEquals(shop, db.pendingRows().single().merchant)

        now = t + hour
        assertEquals(IngestResult.Pending, repo.ingest(note(2000, now)))
        assertEquals(IngestResult.Updated, repo.screen(success(2000, shop)))
        assertEquals(shop, db.pendingRows().single { it.cents == 2000L }.merchant)

        assertEquals(IngestResult.Pending, repo.screen(success(3000)))
        val id = db.pendingRows().single { it.cents == 3000L }.id
        assertTrue(repo.confirm(id, Confirmation(db.category("三餐").id, 3000, "", false)) is ConfirmResult.Ok)
        val booked = db.entries()
        assertEquals(IngestResult.AlreadySeen, repo.screen(detail(3000, now)))
        assertEquals(booked, db.entries())
        assertEquals(2, db.pendingRows().size)
    }

    // W3-10
    @Test
    fun `two real payments seen through two channels are two rows`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(note(at = t))
        repo.ingest(note(at = t + minute))
        repo.screen(detail(at = t))
        repo.screen(detail(at = t + minute))
        assertEquals(listOf(1250L, 1250L), db.pendingRows().map { it.cents })
    }

    // W3-11
    @Test
    fun `the same payment arriving from many places at once is one row`(): Unit = runBlocking {
        repeat(50) { round ->
            val db = inMemoryDb()
            try {
                val (_, repo) = on(db)
                val calls = listOf(async(Dispatchers.IO) { repo.ingest(note()) }) +
                    List(10) { async(Dispatchers.IO) { repo.screen(detail()) } }
                calls.awaitAll()
                assertEquals("round $round", 1, db.total())
            } finally {
                db.close()
            }
        }
    }

    // W3-12
    @Test
    fun `a bill paid before the switch was turned on stores nothing`(): Unit = runBlocking {
        val (db, repo) = on()
        val before = db.dump()
        assertEquals(IngestResult.Discarded, repo.screen(detail(at = t - 3 * day)))
        assertEquals(before, db.dump())
    }

    // W3-13
    @Test
    fun `a bill stays handled after the database is reopened`(): Unit = runBlocking {
        fun open() = TallyDatabase.builder(context, name = fileName).build()
        val first = open()
        assertEquals(IngestResult.Pending, on(first).second.screen(detail()))
        first.close()
        val second = open().also { opened += it }
        assertEquals(IngestResult.AlreadySeen, repo(second).screen(detail()))
        assertEquals(1, second.pendingRows().size)
    }

    // W3-14
    @Test
    fun `confirmed, ignored, wiped or restored bills do not come back`(): Unit = runBlocking {
        val (db, repo) = on()
        for (cents in listOf(100L, 200L, 300L)) repo.screen(detail(cents))
        val (first, second) = db.pendingRows().sortedBy { it.cents }
        repo.confirm(first.id, Confirmation(db.category("三餐").id, first.cents, "", false))
        repo.ignore(second.id)
        suspend fun reread() {
            for (cents in listOf(100L, 200L, 300L)) assertEquals(IngestResult.AlreadySeen, repo.screen(detail(cents)))
        }
        reread()
        assertEquals(2, db.total())

        val backups = BackupRepository(db, context.contentResolver, { now })
        assertEquals(RestoreResult.Ok, backups.restore(backups.snapshot()))
        reread()
        assertEquals(2, db.total())

        WipeRepository(db, { now }, zone).clearEntries()
        reread()
        assertEquals(0, db.total())
    }

    // W3-15
    @Test
    fun `a failed write leaves no identity, memory or result and the retry succeeds`(): Unit = runBlocking {
        val triggers = listOf(
            "BEFORE INSERT ON pending_payment",
            "BEFORE INSERT ON setting WHEN NEW.`key` = '$recentKey'",
        )
        for (where in triggers) {
            val (db, repo) = on()
            db.sql("CREATE TRIGGER boom $where BEGIN SELECT RAISE(ABORT, 'boom'); END")
            val before = db.dump()
            assertEquals(where, IngestResult.Failed, repo.screen(detail()))
            assertEquals(where, IngestResult.Failed, repo.ingest(note(2000)))
            assertEquals(where, before, db.dump())
            db.sql("DROP TRIGGER boom")
            assertEquals(where, IngestResult.Pending, repo.screen(detail()))
            assertEquals(where, 1, db.total())
        }
    }

    // W3-16
    @Test
    fun `with the screen switch never on, notifications behave as before and keep no memory`(): Unit = runBlocking {
        val db = freshDb()
        val repo = repo(db)
        repo.setEnabled(true)
        val keys = db.settingKeys()
        assertEquals(IngestResult.Pending, repo.ingest(note()))
        assertEquals(IngestResult.Pending, repo.ingest(note(at = t + 1000)))
        assertEquals(IngestResult.Unrecognized, repo.ingest(unknownNote()))
        assertEquals(keys, db.settingKeys())
        assertEquals(2, db.pendingRows().size)
        assertEquals(3, db.notificationDao().seenAll().size)
    }

    // W3-17
    @Test
    fun `turning the screen switch off deletes the memory and nothing else`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(note(2000))
        repo.screen(success())
        assertNotEquals(null, db.recent())
        val rows = db.pendingRows()
        val keys = db.settingKeys()

        repo.setScreenEnabled(false)
        assertNull(db.recent())
        assertEquals(keys - recentKey, db.settingKeys())
        assertEquals(rows, db.pendingRows())
        repo.ingest(note(2000, t + 1000))
        assertNull(db.recent())

        repo.setScreenEnabled(true)
        now = t + minute
        assertEquals(IngestResult.Pending, repo.screen(success()))
    }

    // W3-18
    @Test
    fun `screen records need no new schema and no new backup content`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust()
        assertEquals(IngestResult.AutoEntered, repo.screen(detail()))
        assertEquals(IngestResult.Pending, repo.screen(success(2000), taobao))
        assertEquals(IngestResult.Unrecognized, repo.screen(oddPage))

        val version = db.openHelper.writableDatabase.version
        val schema = context.assets.open("app.tally.data.TallyDatabase/$version.json").use { it.readBytes().decodeToString() }
        assertEquals(
            JSONObject(schema).getJSONObject("database").getString("identityHash"),
            db.rows("SELECT identity_hash FROM room_master_table").single()[0],
        )
        assertTrue(db.settingKeys().all { it.startsWith("auto.") })
        assertTrue(db.settingKeys().containsAll(listOf("auto.screen.enabled", "auto.screen.enabledAt", recentKey)))

        val snapshot = BackupRepository(db, context.contentResolver, { now }).snapshot()
        assertEquals(BackupValidation.Ok, BackupValidator.validate(snapshot))
        assertFalse(snapshot.settings.keys.any { it.startsWith("auto.") })
        val other = freshDb()
        val restored = BackupRepository(other, context.contentResolver, { now })
        assertEquals(RestoreResult.Ok, restored.restore(snapshot))
        assertEquals(snapshot, restored.snapshot())
    }

    // W3-19
    @Test
    fun `whatever the screen shows, saved rows stay valid for backup`(): Unit = runBlocking {
        val merchants = Arb.element("", "  ", shop, "虚构超市")
        val pages = Arb.list(Arb.int(0..1_000_000), 1..8)
        checkAll(PropTestConfig(iterations = 25), pages, merchants) { seeds, merchant ->
            val db = inMemoryDb()
            try {
                now = t
                val (_, repo) = on(db)
                repo.ingest(note(100))
                for (seed in seeds) {
                    now += 3 * minute
                    val cents = 100L * (1 + seed % 3)
                    repo.screen(if (seed % 2 == 0) success(cents, merchant.trim()) else detail(cents, now, merchant))
                }
                val identities = db.pendingRows().map { it.identity }
                assertTrue(identities.isNotEmpty())
                assertTrue(identities.all { it.isNotBlank() })
                assertEquals(identities.size, identities.toSet().size)
                for (row in db.pendingRows()) {
                    repo.confirm(row.id, Confirmation(db.category("三餐").id, row.cents, "", true))
                }
                assertTrue(db.notificationDao().merchantRules().none { it.merchant.isBlank() })
                val snapshot = BackupRepository(db, context.contentResolver, { now }).snapshot()
                assertEquals(BackupValidation.Ok, BackupValidator.validate(snapshot))
            } finally {
                db.close()
            }
        }
    }

    // G1
    @Test
    fun `channels are matched by when the money was paid, not by when it was seen`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(note())
        now = t + day
        assertEquals(IngestResult.Updated, repo.screen(detail()))
        assertEquals(1, db.total())

        now = t
        val (old, second) = on()
        second.screen(detail(at = t - day))
        second.ingest(note())
        assertEquals(2, old.total())

        val (late, third) = on()
        third.screen(detail())
        now = t + hour
        assertEquals(IngestResult.AlreadySeen, third.ingest(note()))
        assertEquals(1, late.total())
    }

    // G2
    @Test
    fun `with only the screen switch on, a notification is off and leaves the memory alone`(): Unit = runBlocking {
        val (db, repo) = on(notify = false)
        repo.screen(success(3000))
        val memory = db.recent()
        assertEquals(IngestResult.Off, repo.ingest(note()))
        assertEquals(memory, db.recent())
        assertEquals(IngestResult.Pending, repo.screen(success()))
        assertEquals(1, db.pendingRows().count { it.cents == 1250L })
    }

    // G3
    @Test
    fun `a redelivered notification is dropped before it can touch the memory`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.screen(success())
        assertEquals(IngestResult.AlreadySeen, repo.ingest(note()))
        assertEquals(IngestResult.AlreadySeen, repo.ingest(note()))
        repo.setScreenEnabled(false)
        repo.setScreenEnabled(true)
        assertEquals(IngestResult.AlreadySeen, repo.ingest(note()))
        assertEquals(1, db.total())

        val (other, second) = on()
        second.ingest(note())
        second.ingest(note())
        second.screen(detail(at = t))
        second.screen(detail(at = t + minute))
        assertEquals(2, other.total())
    }
}
