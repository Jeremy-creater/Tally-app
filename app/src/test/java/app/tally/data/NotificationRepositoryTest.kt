package app.tally.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryError
import app.tally.core.entry.EntryType
import app.tally.core.money.AmountError
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.core.money.MoneyResult
import app.tally.core.notify.EntrySource
import app.tally.data.entity.EntryEntity
import app.tally.data.entity.MerchantRuleEntity
import app.tally.data.entity.PendingPaymentEntity
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/** 自动记账的读写：通知进来 → 待确认 / 直接入账 / 没认出 / 丢弃；确认、忽略、信任。全部假数据。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class NotificationRepositoryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val fileName = "notification-repo-test.db"
    private val opened = mutableListOf<TallyDatabase>()

    private val t = noonOf("2026-12-08")
    private var now = t + 60_000

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        context.deleteDatabase(fileName)
    }

    private fun freshDb(): TallyDatabase = inMemoryDb().also { opened += it }

    private fun repo(db: TallyDatabase) = NotificationRepository(db) { now }

    private suspend fun on(db: TallyDatabase = freshDb()): Pair<TallyDatabase, NotificationRepository> {
        val repo = repo(db)
        repo.setEnabled(true)
        return db to repo
    }

    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    private fun yuan(cents: Long) = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"

    private fun note(pkg: String, title: String, text: String, at: Long = t, post: Long = at) =
        IncomingNotification(pkg, title, text, whenMillis = at, postTime = post)

    private fun paid(cents: Long, at: Long = t) = note(wechat, "微信支付", "已支付¥${yuan(cents)}", at)
    private fun paidTo(merchant: String, cents: Long, at: Long = t) = note(wechat, "微信支付", "向${merchant}付款¥${yuan(cents)}", at)
    private fun aliPaid(cents: Long, at: Long = t, merchant: String = "虚构超市") =
        note(alipay, "支付宝", "你向${merchant}付款${yuan(cents)}元", at)
    private fun balance(cents: Long, post: Long = t) = note(wechat, "微信支付", "零钱余额¥${yuan(cents)}", t, post)

    private suspend fun TallyDatabase.idOf(name: String) = category(name).id

    private suspend fun TallyDatabase.trust(merchant: String, category: String = "购物", trusted: Boolean = true) =
        sql("INSERT INTO merchant_rule VALUES ('$merchant', 'EXPENSE', ${idOf(category)}, ${if (trusted) 1 else 0})")

    private suspend fun TallyDatabase.manual(cents: Long, at: Long = t) =
        entryDao().insert(cnyEntry(idOf("三餐"), cents).copy(occurredAt = at))

    private suspend fun TallyDatabase.entries(): List<EntryEntity> = entryDao().getAll()
    private suspend fun TallyDatabase.pendingRows(): List<PendingPaymentEntity> = notificationDao().pending()
    private suspend fun TallyDatabase.rules(): List<MerchantRuleEntity> = notificationDao().merchantRules()

    private fun TallyDatabase.rows(sql: String): List<List<String?>> =
        openHelper.writableDatabase.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
            }
        }

    /** 整个库每张表的每一行。 */
    private fun TallyDatabase.dump(): Map<String, List<List<String?>>> =
        rows("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0]!! }
            .associateWith { rows("SELECT * FROM `$it`").sortedBy(Any::toString) }

    // M34-01
    @Test
    fun `while the switch is off nothing is written, and turning it on processes a redelivery once`(): Unit = runBlocking {
        val db = freshDb()
        val repo = repo(db)
        db.trust("虚构超市")
        assertFalse("default off", repo.isEnabled())
        val all = listOf(paid(1250), balance(35620), aliPaid(4560))

        val untouched = db.dump()
        for (n in all) assertEquals(IngestResult.Off, repo.ingest(n))
        assertEquals(untouched, db.dump())

        repo.setEnabled(false)
        val off = db.dump()
        for (n in all) assertEquals(IngestResult.Off, repo.ingest(n))
        assertEquals(off, db.dump())

        repo.setEnabled(true)
        assertTrue(repo.isEnabled())
        assertEquals(
            listOf(IngestResult.Pending, IngestResult.Unrecognized, IngestResult.AutoEntered),
            all.map { repo.ingest(it) },
        )
        assertEquals(List(3) { IngestResult.AlreadySeen }, all.map { repo.ingest(it) })
        assertEquals(1, db.pendingRows().size)
        assertEquals(1, db.entries().size)
        assertEquals(1, db.notificationDao().unrecognized().size)
    }

    // M34-02
    @Test
    fun `chat messages that mention money leave no trace in any table`(): Unit = runBlocking {
        val (db, repo) = on()
        assertTrue("switch must be on for this to mean anything", repo.isEnabled())
        val marker = "机密-XYZ"
        val chats = Arb.int(0..6)
        checkAll(PropTestConfig(iterations = 30), chats, Arb.long(1L..1_000_000L)) { which, cents ->
            val money = "${yuan(cents)}元 $marker"
            val chat = listOf(
                note(wechat, "张三", "我已支付¥$money"),
                note(wechat, "测试家庭群", "李四: 微信支付收款$money"),
                note(wechat, "微信支付交流群", "已支付¥$money"),
                note(wechat, "微信支付 ", "已支付¥$money"),
                note(wechat, "交易提醒", "你有一笔$money 的支出"),
                note(alipay, "微信支付", "已支付¥$money"),
                note("com.example.chat", "微信支付", "已支付¥$money"),
            )[which]
            val before = db.dump()
            assertEquals(IngestResult.Discarded, repo.ingest(chat))
            val after = db.dump()
            assertEquals(before, after)
            val cells = after.values.flatten().flatten().filterNotNull()
            assertTrue(cells.none { marker in it || "张三" in it || "李四" in it || chat.text in it })
        }
    }

    // M34-03
    @Test
    fun `an untrusted payment waits to be confirmed, dated by the notification`(): Unit = runBlocking {
        val (db, repo) = on()
        assertEquals(IngestResult.Pending, repo.ingest(paidTo("星星便利店", 800).copy(postTime = t + 5000)))
        val row = db.pendingRows().single()
        assertEquals(
            listOf(EntryType.EXPENSE, 800L, "星星便利店", t, now),
            listOf(row.type, row.cents, row.merchant, row.occurredAt, row.createdAt),
        )
        assertEquals(0, db.entries().size)
        assertEquals(listOf(row.identity), db.notificationDao().seenAll().map { it.identity })

        assertEquals(IngestResult.Pending, repo.ingest(note(wechat, "微信支付", "微信支付收款0.01元", t + 1)))
        val income = db.pendingRows().first()
        assertEquals(listOf(EntryType.INCOME, 1L, ""), listOf(income.type, income.cents, income.merchant))
    }

    // M34-03: when 缺失时用送达时间
    @Test
    fun `without a notification time the post time dates the payment`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(paid(500).copy(whenMillis = 0, postTime = t + 7))
        assertEquals(t + 7, db.pendingRows().single().occurredAt)
    }

    private sealed interface Op {
        data class Deliver(val k: Int, val post: Long, val prefix: Boolean) : Op
        data class Confirm(val pick: Int, val trust: Boolean) : Op
        data class Ignore(val pick: Int) : Op
        data object CancelTrust : Op
    }

    // M34-04
    @Test
    fun `any mix of redelivery, confirm, ignore and untrust yields at most one result per notification`(): Unit = runBlocking {
        val ops = Arb.list(Arb.int(0..1_000_000), 1..20)
        checkAll(PropTestConfig(iterations = 30), ops, Arb.boolean()) { seeds, trusted ->
            val (db, repo) = on(inMemoryDb())
            try {
                db.trust("虚构超市", trusted = trusted)
                val base = listOf(aliPaid(1100), paidTo("星星便利店", 2200), paid(3300))
                val identities = mutableMapOf<Int, String>()
                val results = mutableMapOf<Int, Int>()
                var confirmed = 0
                var autos = 0
                for (seed in seeds) {
                    val arg = seed / 8
                    val op = when (seed % 8) {
                        in 0..3 -> Op.Deliver(arg % 3, t + arg % 100_000, arg % 2 == 0)
                        4, 5 -> Op.Confirm(arg, arg % 3 == 0)
                        6 -> Op.Ignore(arg)
                        else -> Op.CancelTrust
                    }
                    when (op) {
                        is Op.Deliver -> {
                            val n = base[op.k].let { it.copy(postTime = op.post, text = if (op.prefix) "[2条]${it.text}" else it.text) }
                            val before = db.notificationDao().seenAll().map { it.identity }.toSet()
                            val result = repo.ingest(n)
                            if (result == IngestResult.AutoEntered) {
                                autos++
                                results.merge(op.k, 1, Int::plus)
                            }
                            (db.notificationDao().seenAll().map { it.identity } - before).singleOrNull()?.let {
                                assertNull("second identity for one notification", identities.put(op.k, it))
                            }
                        }
                        is Op.Confirm -> {
                            val rows = db.pendingRows()
                            if (rows.isNotEmpty()) {
                                val row = rows[op.pick % rows.size]
                                val r = repo.confirm(row.id, Confirmation(db.idOf("三餐"), row.cents, "", op.trust))
                                assertTrue("$r", r is ConfirmResult.Ok)
                                confirmed++
                                results.merge(identities.entries.single { it.value == row.identity }.key, 1, Int::plus)
                            }
                        }
                        is Op.Ignore -> {
                            val rows = db.pendingRows()
                            if (rows.isNotEmpty()) assertTrue(repo.ignore(rows[op.pick % rows.size].id))
                        }
                        Op.CancelTrust -> repo.cancelTrust("虚构超市")
                    }
                    val pending = db.pendingRows()
                    for ((k, identity) in identities) {
                        val total = pending.count { it.identity == identity } + (results[k] ?: 0)
                        assertTrue("notification $k has $total results after $op", total <= 1)
                    }
                    assertEquals("after $op", confirmed + autos, db.entries().size)
                }
                for (n in base) repo.ingest(n)
                assertEquals(3, db.notificationDao().seenAll().size)
            } finally {
                db.close()
            }
        }
    }

    // M34-05
    @Test
    fun `twenty concurrent deliveries give exactly one result`(): Unit = runBlocking {
        context.deleteDatabase(fileName)
        val db = TallyDatabase.builder(context, fileName).build().also { opened += it }
        val repos = listOf(repo(db), repo(db))
        repos[0].setEnabled(true)
        db.trust("虚构超市")
        for ((n, expected) in listOf(paid(1250) to IngestResult.Pending, aliPaid(4560) to IngestResult.AutoEntered)) {
            val results = List(20) { i -> async(Dispatchers.IO) { repos[i % 2].ingest(n) } }.awaitAll()
            assertEquals(1, results.count { it == expected })
            assertEquals(19, results.count { it == IngestResult.AlreadySeen })
        }
        assertEquals(1, db.pendingRows().size)
        assertEquals(1, db.entries().size)
    }

    // M34-06
    @Test
    fun `two equal payments at different times are two`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(aliPaid(4560, t))
        repo.ingest(aliPaid(4560, t + 1))
        assertEquals(2, db.pendingRows().size)

        val (trusted, other) = on()
        trusted.trust("虚构超市")
        assertEquals(IngestResult.AutoEntered, other.ingest(aliPaid(4560, t)))
        assertEquals(IngestResult.AutoEntered, other.ingest(aliPaid(4560, t + 1)))
        assertEquals(2, trusted.entries().size)
        assertEquals(0, trusted.pendingRows().size)
    }

    // M34-07
    @Test
    fun `a trusted payment is entered with notification time, merchant note and no change to last used category`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust("虚构超市")
        SettingsRepository(db).setLastUsedCategory(EntryType.EXPENSE, db.idOf("餐饮"))
        val at = t - 2 * 86_400_000L
        now = t + 999
        assertEquals(IngestResult.AutoEntered, repo.ingest(aliPaid(4560, at).copy(postTime = t)))

        val e = db.entries().single()
        assertEquals(
            EntryEntity(e.id, EntryType.EXPENSE, 4560, Currency.CNY, 4560, 1_000_000, db.idOf("购物"), at, "虚构超市", t + 999, EntrySource.ALIPAY),
            e,
        )
        assertEquals(listOf(e.id), db.notificationDao().seenAll().map { it.entryId })
        assertEquals(db.idOf("餐饮"), SettingsRepository(db).lastUsedCategory(EntryType.EXPENSE))
        assertEquals(0, db.pendingRows().size)
    }

    // M34-08
    @Test
    fun `a trusted payment that looks recorded waits instead`(): Unit = runBlocking {
        // 手动记过
        val (manual, a) = on()
        manual.trust("虚构超市")
        manual.manual(4560, t - 300_000)
        assertEquals(IngestResult.Pending, a.ingest(aliPaid(4560)))
        assertEquals(1, manual.entries().size)
        assertEquals(1, manual.pendingRows().size)

        // 周期账生成的
        val (recurring, b) = on()
        recurring.trust("虚构超市")
        recurring.insertRule(start = "2026-12-08", cents = 4560)
        assertEquals(1, RecurringRepository(recurring, { t }, zone).runCatchUp().generated)
        assertEquals(IngestResult.Pending, b.ingest(aliPaid(4560)))
        assertEquals(1, recurring.entries().size)

        // 旁边那笔本来就是通知记的
        val (auto, c) = on()
        auto.trust("虚构超市")
        auto.trust("虚构书店")
        assertEquals(IngestResult.AutoEntered, c.ingest(aliPaid(4560, merchant = "虚构书店")))
        assertEquals(IngestResult.AutoEntered, c.ingest(aliPaid(4560)))
        assertEquals(2, auto.entries().size)
    }

    // M34-09
    @Test
    fun `a remembered hidden category is still used, another hidden one is refused`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust("虚构超市")
        db.trust("星星便利店", category = "购物", trusted = false)
        val categories = CategoryRepository(db)
        val shopping = db.idOf("购物")
        val study = db.idOf("学习")
        categories.setHidden(shopping, true)
        categories.setHidden(study, true)

        assertEquals(IngestResult.AutoEntered, repo.ingest(aliPaid(4560)))
        assertEquals(shopping, db.entries().single().categoryId)

        repo.ingest(paidTo("星星便利店", 800))
        val item = repo.pending().single()
        assertEquals(shopping, item.categoryId)
        assertEquals(
            ConfirmResult.Rejected(EntryError.CategoryHidden),
            repo.confirm(item.id, Confirmation(study, 800, "", false)),
        )
        assertEquals(1, db.entries().size)
        assertTrue(repo.confirm(item.id, Confirmation(shopping, 800, "", false)) is ConfirmResult.Ok)
        assertEquals(listOf(shopping, shopping), db.entries().map { it.categoryId })
    }

    // M34-10
    @Test
    fun `confirm records the edited values and remembers the chosen category`(): Unit = runBlocking {
        val (db, repo) = on()
        SettingsRepository(db).setLastUsedCategory(EntryType.EXPENSE, db.idOf("购物"))
        repo.ingest(paidTo("星星便利店", 800))
        val item = repo.pending().single()
        // 金额文字由界面解析，仓库只收整数分
        assertEquals(MoneyResult.Err(AmountError.NotANumber), AmountParser.parseYuanToCents("1,2.5"))

        now = t + 5_000
        val meals = db.idOf("三餐")
        val result = repo.confirm(item.id, Confirmation(meals, 950, "午饭", trust = false))
        val e = db.entries().single()
        assertEquals(ConfirmResult.Ok(e.id), result)
        assertEquals(EntryEntity(e.id, EntryType.EXPENSE, 950, Currency.CNY, 950, 1_000_000, meals, t, "午饭", t + 5_000, EntrySource.WECHAT), e)
        assertEquals(0, db.pendingRows().size)
        assertEquals(listOf(e.id), db.notificationDao().seenAll().map { it.entryId })
        assertEquals(listOf(MerchantRuleEntity("星星便利店", EntryType.EXPENSE, meals, false)), db.rules())
        assertEquals(db.idOf("购物"), SettingsRepository(db).lastUsedCategory(EntryType.EXPENSE))

        assertEquals(IngestResult.Pending, repo.ingest(paidTo("星星便利店", 600, t + 1)))
        assertEquals(meals, repo.pending().single().categoryId)
        assertEquals(1, db.entries().size)
    }

    // M34-10 / M37-02 的数据来源
    @Test
    fun `the pending list shows guess, possible duplicate and trust state as they are now`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust("虚构超市")
        repo.ingest(paidTo("星星便利店", 800))
        val before = repo.pending().single()
        val other = db.categoryDao().parents(EntryType.EXPENSE).single { it.name == "其他" }.id
        assertEquals(
            PendingItem(before.id, EntryType.EXPENSE, 800, "星星便利店", t, other, possibleDuplicate = false, trusted = false),
            before,
        )
        assertTrue(before.canTrust)

        val added = db.manual(800, t + 60_000)
        assertTrue(repo.pending().single().possibleDuplicate)
        EntryRepository(db).delete(added)
        assertFalse(repo.pending().single().possibleDuplicate)

        db.manual(4560)
        repo.ingest(aliPaid(4560))
        val trusted = repo.pending().single { it.merchant == "虚构超市" }
        assertEquals(listOf(true, true, db.idOf("购物")), listOf(trusted.trusted, trusted.possibleDuplicate, trusted.categoryId))

        repo.ingest(note(wechat, "微信支付", "微信支付收款1.00元", t + 1))
        repo.ingest(paid(100, t + 2))
        assertFalse(repo.pending().single { it.type == EntryType.INCOME }.canTrust)
        assertFalse(repo.pending().single { it.type == EntryType.EXPENSE && it.merchant == "" }.canTrust)
        assertEquals(4, repo.pendingCount())
    }

    // M34-11
    @Test
    fun `an invalid confirmation is typed and changes nothing`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(paidTo("星星便利店", 800))
        repo.ingest(paidTo("星星便利店", 801, t + 1))
        val (first, second) = repo.pending().map { it.id }
        val meals = db.idOf("三餐")
        val salary = db.idOf("工资")
        val cap = AmountParser.MAX_CENTS
        val bad = listOf(
            Confirmation(meals, 0, "", false) to EntryError.NonPositiveAmount,
            Confirmation(meals, -1, "", false) to EntryError.NonPositiveAmount,
            Confirmation(meals, cap + 1, "", false) to EntryError.OverCap,
            Confirmation(null, 800, "", false) to EntryError.NoCategory,
            Confirmation(99_999, 800, "", false) to EntryError.UnknownCategory,
            Confirmation(salary, 800, "", false) to EntryError.CategoryTypeMismatch,
        )
        val before = db.dump()
        for ((input, error) in bad) {
            assertEquals(ConfirmResult.Rejected(error), repo.confirm(first, input))
            assertEquals(before, db.dump())
        }
        assertEquals(ConfirmResult.NotFound, repo.confirm(99_999, Confirmation(meals, 800, "", false)))
        assertEquals(before, db.dump())

        assertTrue(repo.confirm(first, Confirmation(meals, cap, "", false)) is ConfirmResult.Ok)
        assertTrue(repo.confirm(second, Confirmation(meals, 1, "", false)) is ConfirmResult.Ok)
        assertEquals(setOf(cap, 1L), db.entries().map { it.cnyCents }.toSet())
    }

    // M34-12
    @Test
    fun `confirming or ignoring twice, or both, never gives a second entry`(): Unit = runBlocking {
        val (db, repo) = on()
        val input = Confirmation(db.idOf("三餐"), 800, "", false)
        suspend fun add(at: Long): Long {
            repo.ingest(paid(800, at))
            return repo.pending().single().id
        }

        val twice = add(t)
        assertTrue(repo.confirm(twice, input) is ConfirmResult.Ok)
        assertEquals(ConfirmResult.NotFound, repo.confirm(twice, input))
        assertFalse(repo.ignore(twice))
        assertEquals(1, db.entries().size)

        val many = add(t + 1)
        val results = List(10) { async(Dispatchers.IO) { repo.confirm(many, input) } }.awaitAll()
        assertEquals(1, results.count { it is ConfirmResult.Ok })
        assertEquals(9, results.count { it == ConfirmResult.NotFound })
        assertEquals(2, db.entries().size)

        val ignored = add(t + 2)
        assertTrue(repo.ignore(ignored))
        assertEquals(ConfirmResult.NotFound, repo.confirm(ignored, input))
        assertEquals(2, db.entries().size)

        repeat(10) { i ->
            val racing = add(t + 100 + i)
            val entriesBefore = db.entries().size
            val confirm = async(Dispatchers.IO) { repo.confirm(racing, input) }
            val ignore = async(Dispatchers.IO) { repo.ignore(racing) }
            val confirmed = confirm.await() is ConfirmResult.Ok
            assertTrue("exactly one wins", confirmed != ignore.await())
            assertEquals(entriesBefore + if (confirmed) 1 else 0, db.entries().size)
            assertEquals(0, db.pendingRows().size)
        }
    }

    // M34-13
    @Test
    fun `an ignored payment is gone for good and teaches nothing`(): Unit = runBlocking {
        val (db, repo) = on()
        val n = paidTo("星星便利店", 800)
        repo.ingest(n)
        assertTrue(repo.ignore(repo.pending().single().id))
        assertEquals(0, db.pendingRows().size)
        assertEquals(IngestResult.AlreadySeen, repo.ingest(n))
        assertEquals(0, db.pendingRows().size)
        assertEquals(0, db.entries().size)
        assertEquals(emptyList<MerchantRuleEntity>(), db.rules())
    }

    // M34-14
    @Test
    fun `trust follows the checkbox, only for expenses with a merchant, and can be cancelled`(): Unit = runBlocking {
        val (db, repo) = on()
        val meals = db.idOf("三餐")
        repo.ingest(aliPaid(100, t))
        repo.confirm(repo.pending().single().id, Confirmation(meals, 100, "", trust = true))
        assertEquals(listOf("虚构超市"), repo.trustedMerchants().map { it.merchant })
        assertEquals(IngestResult.AutoEntered, repo.ingest(aliPaid(200, t + 1)))

        db.manual(300, t + 2)
        assertEquals(IngestResult.Pending, repo.ingest(aliPaid(300, t + 2)))
        repo.confirm(repo.pending().single().id, Confirmation(meals, 300, "", trust = false))
        assertEquals(emptyList<Any>(), repo.trustedMerchants())
        assertEquals(IngestResult.Pending, repo.ingest(aliPaid(400, t + 3)))
        repo.confirm(repo.pending().single().id, Confirmation(meals, 400, "", trust = true))

        repo.cancelTrust("虚构超市")
        assertEquals(listOf(MerchantRuleEntity("虚构超市", EntryType.EXPENSE, meals, false)), db.rules())
        assertEquals(IngestResult.Pending, repo.ingest(aliPaid(500, t + 4)))
        assertEquals(meals, repo.pending().single().categoryId)
        repo.ignore(repo.pending().single().id)

        // 收入：记分类、不信任；没有商户名：什么都不记
        val salary = db.idOf("工资")
        repo.ingest(note(wechat, "微信支付", "微信支付收款1.00元", t + 5))
        repo.confirm(repo.pending().single().id, Confirmation(salary, 100, "", trust = true))
        repo.ingest(paid(600, t + 6))
        repo.confirm(repo.pending().single().id, Confirmation(meals, 600, "", trust = true))
        assertEquals(listOf(MerchantRuleEntity("虚构超市", EntryType.EXPENSE, meals, false)), db.rules())
        assertEquals(emptyList<Any>(), repo.trustedMerchants())

        // 收入带商户名只能手工造（现在的识别规则不从收款通知里取商户）
        db.sql("INSERT INTO pending_payment VALUES (500, 'fake-income', 'INCOME', 100, '虚构公司', $t, $t, NULL)")
        repo.confirm(500, Confirmation(salary, 100, "", trust = true))
        assertEquals(
            MerchantRuleEntity("虚构公司", EntryType.INCOME, salary, false),
            db.rules().single { it.merchant == "虚构公司" },
        )
    }

    private suspend fun failingOn(db: TallyDatabase, event: String, block: suspend () -> Unit) {
        val before = db.dump()
        db.sql("CREATE TRIGGER boom BEFORE $event BEGIN SELECT RAISE(ABORT, 'boom'); END")
        block()
        db.sql("DROP TRIGGER boom")
        assertEquals("after failing $event", before, db.dump())
    }

    // M34-15
    @Test
    fun `a failure while taking in a notification leaves no identity behind, so a retry works`(): Unit = runBlocking {
        val (db, repo) = on()
        db.trust("虚构超市")
        failingOn(db, "INSERT ON pending_payment") { assertEquals(IngestResult.Failed, repo.ingest(paid(800))) }
        failingOn(db, "INSERT ON entry") { assertEquals(IngestResult.Failed, repo.ingest(aliPaid(4560))) }
        failingOn(db, "INSERT ON unrecognized_notification") { assertEquals(IngestResult.Failed, repo.ingest(balance(100))) }
        assertEquals(0, db.notificationDao().seenAll().size)

        assertEquals(IngestResult.Pending, repo.ingest(paid(800)))
        assertEquals(IngestResult.AutoEntered, repo.ingest(aliPaid(4560)))
        assertEquals(1, db.pendingRows().size)
        assertEquals(1, db.entries().size)
    }

    // M34-15
    @Test
    fun `a failure halfway through confirm rolls everything back, so a retry works`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(paidTo("星星便利店", 800))
        val id = repo.pending().single().id
        val input = Confirmation(db.idOf("三餐"), 800, "", false)
        failingOn(db, "INSERT ON merchant_rule") { assertEquals(ConfirmResult.Failed, repo.confirm(id, input)) }
        failingOn(db, "DELETE ON pending_payment") { assertEquals(ConfirmResult.Failed, repo.confirm(id, input)) }

        assertTrue(repo.confirm(id, input) is ConfirmResult.Ok)
        assertEquals(1, db.entries().size)
        assertEquals(0, db.pendingRows().size)
        assertEquals(1, db.rules().size)
    }

    // M34-16
    @Test
    fun `an unrecognised payment notification is kept as received, a discarded one is not`(): Unit = runBlocking {
        val (db, repo) = on()
        val n = note(wechat, "微信支付", "[2条]微信支付: 零钱余额¥356.20", t, post = t + 3)
        assertEquals(IngestResult.Unrecognized, repo.ingest(n))
        val kept = repo.unrecognized().single()
        assertEquals(listOf(wechat, "微信支付", n.text, t + 3), listOf(kept.source, kept.title, kept.text, kept.postedAt))
        assertEquals(0, db.pendingRows().size)
        assertEquals(IngestResult.AlreadySeen, repo.ingest(n))
        assertEquals(1, repo.unrecognized().size)

        val before = db.dump()
        assertEquals(IngestResult.Discarded, repo.ingest(note(wechat, "微信支付", "")))
        assertEquals(IngestResult.Discarded, repo.ingest(note(wechat, "微信支付", "支付有礼，快来看看")))
        assertEquals(before, db.dump())
    }

    // M34-17
    @Test
    fun `only the newest twenty unrecognised items are kept and removed ones never return`(): Unit = runBlocking {
        val (_, repo) = on()
        // 送达顺序故意和时间顺序不同
        val items = (1..20).map { balance(it.toLong(), post = t + (it * 7) % 20) }
        for (n in items) repo.ingest(n)
        assertEquals(20, repo.unrecognized().size)
        val oldest = items.single { it.postTime == t }

        repo.ingest(balance(21, post = t + 100))
        fun texts(list: List<UnrecognizedNotification>) = list.map { it.text }.toSet()
        assertEquals(20, repo.unrecognized().size)
        assertFalse(oldest.text in texts(repo.unrecognized()))

        val ancient = balance(22, post = t - 1)
        repo.ingest(ancient)
        assertEquals(20, repo.unrecognized().size)
        assertFalse(ancient.text in texts(repo.unrecognized()))

        val victim = repo.unrecognized()[3]
        repo.deleteUnrecognized(victim.id)
        assertEquals(19, repo.unrecognized().size)
        val remaining = repo.unrecognized()
        for (n in items + ancient) assertEquals(IngestResult.AlreadySeen, repo.ingest(n))
        assertEquals(remaining, repo.unrecognized())
    }

    // M34-01 / R9
    @Test
    fun `turning the switch off keeps waiting items usable`(): Unit = runBlocking {
        val (db, repo) = on()
        repo.ingest(paid(800))
        repo.ingest(balance(100))
        repo.setEnabled(false)
        assertEquals(1, repo.pending().size)
        assertEquals(1, repo.unrecognized().size)
        assertTrue(repo.confirm(repo.pending().single().id, Confirmation(db.idOf("三餐"), 800, "", false)) is ConfirmResult.Ok)
        assertEquals(1, db.entries().size)
    }
}
