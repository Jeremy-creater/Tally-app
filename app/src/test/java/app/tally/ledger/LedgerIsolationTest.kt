package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.data.BackupRepository
import app.tally.data.RestoreResult
import app.tally.core.backup.BackupSnapshot
import app.tally.core.recurring.Frequency
import app.tally.data.entity.RecurringRuleEntity
import app.tally.data.epochDay
import app.tally.data.meta.LedgerCreateResult
import app.tally.data.sql
import app.tally.ui.UiFixture
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 两本账本互不影响（M6-6.07，变形关系）：在一本上做任何操作序列，另一本的整库快照和通知表一行不变。
 * 全部假数据、真文件。
 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class LedgerIsolationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    /** 一步操作：[kind] 选做什么，[n]、[m] 是这步用的随机数。 */
    private data class Op(val kind: Int, val n: Long, val m: Int)

    private val ops = Arb.list(Arb.bind(Arb.int(0..8), Arb.long(1L..2_000_000L), Arb.int(0..500)) { k, n, m -> Op(k, n, m) }, 1..10)

    private suspend fun container(hub: LedgerHub, id: Long): LedgerContainer = hub.withLedger(id) { it } ?: run {
        fail("ledger $id not obtainable")
        error("unreachable")
    }

    private fun backup(c: LedgerContainer) = BackupRepository(c.db, app.contentResolver, clock = { 0L })

    /** 一本账本能看到的全部数据：整库快照 + 两张通知表。 */
    private suspend fun state(c: LedgerContainer): Triple<BackupSnapshot, Int, Int> {
        val sql = c.db.openHelper.readableDatabase
        val unrecognized = sql.query("SELECT COUNT(*) FROM unrecognized_notification").use { it.moveToNext(); it.getInt(0) }
        val seen = sql.query("SELECT COUNT(*) FROM seen_notification").use { it.moveToNext(); it.getInt(0) }
        return Triple(backup(c).snapshot(), unrecognized, seen)
    }

    private suspend fun apply(c: LedgerContainer, op: Op, other: BackupSnapshot) {
        val db = c.db
        val expense = db.categoryDao().getAll().filter { it.type == EntryType.EXPENSE }
        when (op.kind) {
            0 -> if (expense.isNotEmpty()) {
                val cat = expense[op.m % expense.size]
                val tags = listOf("甲", "乙").filterIndexed { i, _ -> (op.m shr i) and 1 == 1 }.toSet()
                c.entries.add(ValidEntry(EntryType.EXPENSE, op.n, Currency.CNY, op.n, 1_000_000, cat.id, UiFixture.now, "假$op", tags))
            }
            1 -> db.entryDao().getAll().firstOrNull()?.let { c.entries.delete(it.id) }
            2 -> {
                val all = db.categoryDao().getAll()
                if (all.isNotEmpty()) c.categories.rename(all[op.m % all.size].id, "改${op.m}")
            }
            3 -> c.budgets.setTotal(op.n)
            4 -> if (expense.isNotEmpty()) {
                db.recurringDao().insert(
                    RecurringRuleEntity(
                        type = EntryType.EXPENSE, categoryId = expense[op.m % expense.size].id, currency = Currency.CNY, originalCents = op.n,
                        note = "假周期", frequency = Frequency.MONTHLY, startDay = epochDay("2026-12-01"), handledThroughDay = null,
                        lastGeneratedDay = null, paused = false, createdAt = 1,
                    ),
                )
                c.recurring.runCatchUp()
            }
            5 -> c.settings.setRate(Currency.USD, op.n)
            6 -> c.tags.add("标签${op.m}")
            7 -> c.wipe.clearEntries()
            8 -> assertEquals(RestoreResult.Ok, backup(c).restore(other))
        }
    }

    private fun seedNotifications(c: LedgerContainer, tag: String) {
        c.db.sql("INSERT INTO seen_notification VALUES ('$tag-s1', 5, NULL)")
        c.db.sql("INSERT INTO unrecognized_notification (source, title, text, postedAt) VALUES ('com.tencent.mm', '$tag', 'x', 9)")
    }

    @Test
    fun `M6-6_07 anything done in one ledger leaves the other ledger's data identical`() = runBlocking {
        val container = files.start()
        val hub = container.hub
        val created = hub.create(LedgerType.CASHBOOK, "旅行")
        assertTrue("expected Created, got $created", created is LedgerCreateResult.Created)
        val a = container(hub, 1)
        val b = container(hub, (created as LedgerCreateResult.Created).id)
        UiFixture.seedFDec(a.db)
        seedNotifications(a, "A")
        seedNotifications(b, "B")

        for ((target, watched) in listOf(b to a, a to b)) {
            checkAll(PropTestConfig(iterations = 15), ops) { seq ->
                val before = state(watched)
                for (op in seq) apply(target, op, before.first)
                assertEquals("ops $seq changed the other ledger", before, state(watched))
            }
        }
    }
}
