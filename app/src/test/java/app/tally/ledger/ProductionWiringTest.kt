package app.tally.ledger

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.lock.PinHasher
import app.tally.core.money.Currency
import app.tally.data.NotificationRepository
import app.tally.data.TallyDatabase
import app.tally.data.category
import app.tally.data.entryDays
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.notify.PaymentNotificationListener
import app.tally.notify.WECHAT
import app.tally.notify.notification
import app.tally.notify.posted
import app.tally.security.LockGate
import app.tally.security.LockSettingsRepository
import app.tally.ui.AppContainer
import app.tally.ui.UiFixture
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** 正式接线（meta.db + tally.db 真文件）和单账本测试模式。全部假数据。 */
@RunWith(AndroidJUnit4::class)
class ProductionWiringTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    @Test
    fun `M6-5_01 test mode keeps the lock in the db it was given`() = runBlocking {
        val db = inMemoryDb()
        try {
            val hasher = PinHasher(1000)
            val container = AppContainer(db, clock = { UiFixture.now }, zone = UiFixture.zone, pinHasher = hasher)
            container.lockSettings.setPin("123456")
            assertTrue(db.settingDao().get(LockSettingsRepository.KEY_PIN_HASH)!!.startsWith(PinHasher.SCHEME))
            assertEquals("true", db.settingDao().get(LockSettingsRepository.KEY_ENABLED))

            val db2 = inMemoryDb()
            try {
                LockSettingsRepository(db2, hasher).setPin("654321")
                val second = AppContainer(db2, clock = { UiFixture.now }, zone = UiFixture.zone, pinHasher = hasher)
                second.appLock.load()
                assertEquals(LockGate.Locked, second.appLock.gate.value)
            } finally {
                db2.close()
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `M6-5_02 production wiring opens meta_db and tally_db and writes land in tally_db`() = runBlocking {
        val container = files.track(AppContainer.get(app))
        val db = container.db
        container.entries.add(
            ValidEntry(EntryType.EXPENSE, 3000, Currency.CNY, 3000, 1_000_000, db.category("三餐").id, UiFixture.now, "", emptySet()),
        )
        files.stop(container)

        assertTrue(files.exists(META))
        assertTrue(files.exists(TALLY))
        val direct = TallyDatabase.builder(app).build()
        try {
            val e = direct.entryDao().getAll().single()
            assertEquals(listOf<Any>(3000L, direct.category("三餐").id), listOf<Any>(e.cnyCents, e.categoryId))
        } finally {
            direct.close()
        }
        assertEquals(listOf(1L), files.ledgerIds())
        assertEquals("生活账本", files.raw(META) { it.rawQuery("SELECT name FROM ledger", null).use { c -> c.moveToNext(); c.getString(0) } })
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(11, files.userVersion(TALLY))
    }

    private val tables = mapOf(
        "category" to "id",
        "entry" to "id",
        "tag" to "id",
        "entry_tag" to "entryId, tagId",
        "setting" to "`key`",
        "category_budget" to "categoryId",
        "recurring_rule" to "id",
        "pending_payment" to "id",
        "merchant_rule" to "merchant, type",
        "seen_notification" to "identity",
        "unrecognized_notification" to "id",
        "sqlite_sequence" to "name",
    )

    private fun dump(db: SQLiteDatabase): Map<String, List<List<String?>>> = tables.mapValues { (table, order) ->
        db.rawQuery("SELECT * FROM $table ORDER BY $order", null).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
            }
        }
    }

    @Test
    fun `M6-5_03 upgrading an existing install changes nothing in tally_db except lock rows`() = runBlocking {
        files.withTally { db ->
            UiFixture.seedFDec(db)
            db.insertRule("2026-12-15", note = "假的周期账")
            val food = db.category("三餐").id
            val sql = db.openHelper.writableDatabase
            sql.execSQL("INSERT INTO category_budget VALUES ($food, 50000)")
            sql.execSQL("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', $food, 1)")
            sql.execSQL(
                "INSERT INTO pending_payment (identity, type, cents, merchant, occurredAt, createdAt, source) " +
                    "VALUES ('p1', 'EXPENSE', 800, '虚构便利店', 1, 2, 'WECHAT')",
            )
            sql.execSQL("INSERT INTO seen_notification VALUES ('s1', 5, NULL)")
            sql.execSQL("INSERT INTO unrecognized_notification (source, title, text, postedAt) VALUES ('com.tencent.mm', 't', 'x', 9)")
            db.settingDao().put(NotificationRepository.ENABLED_KEY, "true")
            db.settingDao().put(NotificationRepository.ENABLED_AT_KEY, "123")
            db.settingDao().put("rate.USD", "7123400")
            db.settingDao().put("rate.USDT", "7100000")
            LockSettingsRepository(db, files.hasher) { files.boot }.setPin("123456")
            LockSettingsRepository(db, files.hasher) { files.boot }.attemptPin("000000")
        }
        val before = files.raw(TALLY, ::dump)
        assertEquals(3, before.getValue("setting").count { row -> row.first()!!.startsWith("key=lock.") })

        files.stop(files.start())

        val expected = before + ("setting" to before.getValue("setting").filterNot { it.first()!!.startsWith("key=lock.") })
        assertEquals(expected, files.raw(TALLY, ::dump))
        // 规格变化（M7-8）：数据库升到第 7 版，只多了投资的空表；这里要测的行为不变。
        // 规格变化（M8-5、第 9 版）：数据库升到第 10 版，只改了兑换表一列的单位；这里要测的行为不变。
        assertEquals(11, files.userVersion(TALLY))
    }

    @Test
    fun `M6-5_07 no lock before means no lock after`() = runBlocking {
        files.withTally { it.settingDao().put("some.key", "x") }
        val before = files.settings(TALLY)
        val container = files.start()
        container.appLock.load()
        assertEquals(LockGate.Unlocked, container.appLock.gate.value)
        files.stop(container)

        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(TALLY))
        assertEquals(emptyList<Pair<String, String>>(), files.lockRows(META))
        assertEquals(before, files.settings(TALLY))
        assertTrue(files.exists(META))
    }

    private fun nineOn(date: String): Long = LocalDateTime.parse("${date}T09:00").atZone(UiFixture.zone).toInstant().toEpochMilli()

    @Test
    fun `M6-5_08 the recurring receiver works through production wiring`() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        files.withTally { it.insertRule("2026-12-08") }
        val container = files.start()
        app.sendBroadcast(android.content.Intent("app.tally.action.RECURRING_ALARM").setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        requireNotNull(container.automation).awaitIdle()
        files.stop(container)

        assertEquals(listOf("2026-12-08"), files.withTally { it.entryDays() })
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs }
        assertEquals(listOf(nineOn("2027-01-08")), alarms)
        assertTrue(files.exists(META))
    }

    @Test
    fun `M6-5_09 the notification listener works through production wiring`() = runBlocking {
        val t = UiFixture.now
        files.withTally { NotificationRepository(it) { t - 60_000 }.setEnabled(true) }
        val container = files.start()
        val service = Robolectric.buildService(PaymentNotificationListener::class.java).create().get()
        service.onNotificationPosted(posted(WECHAT, notification("微信支付", "已支付¥12.00", t)))
        container.notificationIntake.awaitIdle()
        files.stop(container)

        val pending = files.withTally { it.notificationDao().pending() }
        assertEquals(listOf(1200L), pending.map { it.cents })
        assertTrue(files.exists(META))
    }
}
