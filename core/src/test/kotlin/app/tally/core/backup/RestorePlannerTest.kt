package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.cashbookLedger
import app.tally.core.backup.AppBackupSamples.investLedger
import app.tally.core.ledger.LedgerType
import io.kotest.property.PropTestConfig
import io.kotest.property.RandomSource
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 恢复规划（矩阵 4.14～4.20、补充 A4）。 */
class RestorePlannerTest {
    private fun cash(id: Long, name: String) = PlanLedger(id, name, LedgerType.CASHBOOK)
    private fun invest(id: Long, name: String) = PlanLedger(id, name, LedgerType.INVESTMENT)

    private fun old(
        id: Long,
        name: String,
        auto: Map<String, String> = emptyMap(),
        seen: Set<String> = emptySet(),
        unrecognized: List<LocalUnrecognized> = emptyList(),
        type: LedgerType = LedgerType.CASHBOOK,
    ) = OldLedger(id, name, type, auto, seen, unrecognized)

    private fun backup(vararg ledgers: BackupLedger, target: Long?) =
        AppBackup(createdAt = 1, ledgers = ledgers.toList(), lastUsedLedgerId = ledgers.firstOrNull()?.id ?: 0, targetLedgerId = target)

    private fun on(at: String) = mapOf("auto.enabled" to "true", "auto.enabledAt" to at)
    private val off = mapOf("auto.enabled" to "false")

    private fun note(text: String) = LocalUnrecognized("com.fake.pay", "支付", text, 1_796_700_000_000)

    private fun state(auto: Map<String, String> = emptyMap(), seen: Set<String> = emptySet(), unrecognized: List<LocalUnrecognized> = emptyList()) =
        LocalState(auto, seen, unrecognized)

    // 4.14
    @Test
    fun `an old backup goes to the life cashbook, else ledger 1, else a new one`() {
        fun target(vararg l: PlanLedger) = RestorePlanner.legacyTarget(l.toList())
        assertEquals(LegacyTarget.Overwrite(5), target(cash(1, "旅行"), cash(5, "生活账本")))
        assertEquals(LegacyTarget.Overwrite(5), target(cash(1, "旅行"), cash(5, " 生活账本 ")))
        assertEquals(LegacyTarget.Overwrite(1), target(cash(2, "旅行"), cash(1, "改过名")))
        assertEquals(LegacyTarget.Create("生活账本"), target(cash(2, "旅行")))
        assertEquals(LegacyTarget.Create("生活账本"), target(invest(1, "A股"), invest(3, "港美股")))
        assertEquals(LegacyTarget.Create("生活账本"), target())
        assertEquals(LegacyTarget.Create("生活账本-2"), target(invest(2, "生活账本")))
        assertEquals(LegacyTarget.Create("生活账本-3"), target(invest(2, "生活账本"), invest(3, "生活账本-2")))
        assertEquals(LegacyTarget.Create("生活账本-3"), target(invest(2, "生活账本"), cash(3, "生活账本-2")))
        assertEquals(LegacyTarget.Create("生活账本"), target(invest(1, "A股")))
        assertEquals(LegacyTarget.Overwrite(1), target(invest(2, "生活账本"), cash(1, "旧")))
    }

    // 4.15
    @Test
    fun `switches follow the ledger name not its id, and never come from an investment ledger`() {
        val b = backup(cashbookLedger(10, "T"), cashbookLedger(11, "A"), cashbookLedger(12, " b "), cashbookLedger(13, "C"), target = 10)
        val phone = listOf(
            old(2, "B", on("2")),
            old(1, "a", on("1")),
            old(3, "C", on("3"), type = LedgerType.INVESTMENT),
        )
        val plan = RestorePlanner.localState(phone, 2, b)
        assertEquals(on("1"), plan.getValue(11).auto)
        assertEquals(on("2"), plan.getValue(12).auto)
        assertEquals(emptyMap<String, String>(), plan.getValue(13).auto)
    }

    // 4.16
    @Test
    fun `a new target that matches no old name receives the old target's switches`() {
        val plan = RestorePlanner.localState(listOf(old(1, "旧", on("77"))), 1, backup(cashbookLedger(9, "新"), target = 9))
        assertEquals(on("77"), plan.getValue(9).auto)
    }

    // 4.17
    @Test
    fun `the old target's switches beat a same named non target ledger`() {
        val phone = listOf(old(1, "旧", on("5")), old(2, "新", off))
        val plan = RestorePlanner.localState(phone, 1, backup(cashbookLedger(9, "新"), cashbookLedger(10, "旧"), target = 9))
        assertEquals(on("5"), plan.getValue(9).auto)
        assertEquals(on("5"), plan.getValue(10).auto)
    }

    // A4
    @Test
    fun `an old target without switches leaves the new target without switches`() {
        val phone = listOf(old(1, "A"), old(2, "B", on("9")))
        val plan = RestorePlanner.localState(phone, 1, backup(cashbookLedger(5, "B"), target = 5))
        assertEquals(emptyMap<String, String>(), plan.getValue(5).auto)
    }

    // 4.18
    @Test
    fun `unrecognized notices move from the old target to the new target only`() {
        val phone = listOf(
            old(1, "旧目标", unrecognized = listOf(note("一"), note("二"))),
            old(2, "别的", unrecognized = listOf(note("三"))),
        )
        val b = backup(cashbookLedger(5, "别的"), cashbookLedger(6, "新目标"), target = 6)
        val plan = RestorePlanner.localState(phone, 1, b)
        assertEquals(listOf(note("一"), note("二")), plan.getValue(6).unrecognized)
        assertEquals(emptyList<LocalUnrecognized>(), plan.getValue(5).unrecognized)

        for (noTarget in listOf(null, 99L)) {
            val none = RestorePlanner.localState(phone, noTarget, b)
            assertEquals(setOf(5L, 6L), none.keys)
            assertEquals(emptyList<LocalUnrecognized>(), none.getValue(5).unrecognized)
            assertEquals(emptyList<LocalUnrecognized>(), none.getValue(6).unrecognized)
        }
    }

    // 4.19
    @Test
    fun `no cashbook on either side`() {
        val phone = listOf(old(1, "A", on("1"), setOf("x"), listOf(note("一"))))
        assertEquals(emptyMap<Long, LocalState>(), RestorePlanner.localState(phone, 1, backup(investLedger(3, "A股"), target = null)))
        val bare = listOf(old(1, "A股", type = LedgerType.INVESTMENT))
        val b = backup(cashbookLedger(5, "A股"), cashbookLedger(6, "B"), investLedger(7, "C"), target = 6)
        assertEquals(mapOf(5L to state(), 6L to state()), RestorePlanner.localState(bare, null, b))
        assertEquals(mapOf(5L to state(), 6L to state()), RestorePlanner.localState(emptyList(), null, b))
    }

    private class Scenario(val phone: List<OldLedger>, val targetId: Long?, val backup: AppBackup, val rnd: kotlin.random.Random) {
        override fun toString() = "phone=$phone target=$targetId backup=${backup.ledgers.map { it.id to it.name }} newTarget=${backup.targetLedgerId}"
    }

    private val scenarios = arbitrary { rs: RandomSource ->
        val rnd = rs.random
        val pool = listOf("生活账本", "旅行", "A", "B", "新", "旧")
        fun autos() = listOf(emptyMap(), on("1"), on("2"), off, mapOf("auto.enabledAt" to "3"))[rnd.nextInt(5)]
        val phone = pool.shuffled(rnd).take(rnd.nextInt(0, 6)).mapIndexed { i, name ->
            val cashbook = rnd.nextInt(3) > 0
            old(
                i + 1L, name,
                auto = if (cashbook) autos() else emptyMap(),
                seen = if (cashbook) List(rnd.nextInt(0, 4)) { "s${rnd.nextInt(12)}" }.toSet() else emptySet(),
                unrecognized = if (cashbook) List(rnd.nextInt(0, 3)) { note("$i-$it") } else emptyList(),
                type = if (cashbook) LedgerType.CASHBOOK else LedgerType.INVESTMENT,
            )
        }
        val cashbooks = phone.filter { it.type == LedgerType.CASHBOOK }
        val targetId = if (cashbooks.isEmpty()) null else cashbooks.random(rnd).id
        val ledgers = pool.shuffled(rnd).take(rnd.nextInt(1, 6)).mapIndexed { i, name ->
            if (rnd.nextInt(3) > 0) cashbookLedger(100L + i, name) else investLedger(100L + i, name)
        }
        val newCashbooks = ledgers.filter { it.type == LedgerType.CASHBOOK }
        val b = AppBackup(
            createdAt = 1, ledgers = ledgers, lastUsedLedgerId = ledgers.first().id,
            targetLedgerId = if (newCashbooks.isEmpty()) null else newCashbooks.random(rnd).id,
        )
        Scenario(phone, targetId, b, rnd)
    }

    // 4.20, A4
    @Test
    fun `for any phone and backup nothing seen is lost and the effective switches do not change`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1_000), scenarios) { s ->
            val plan = RestorePlanner.localState(s.phone, s.targetId, s.backup)
            val cashbookIds = s.backup.ledgers.filter { it.type == LedgerType.CASHBOOK }.map { it.id }.toSet()
            assertEquals(cashbookIds, plan.keys)
            val allSeen = s.phone.filter { it.type == LedgerType.CASHBOOK }.flatMap { it.seen }.toSet()
            for (state in plan.values) assertEquals(allSeen, state.seen)
            val oldTarget = s.phone.firstOrNull { it.id == s.targetId }
            s.backup.targetLedgerId?.let { newTarget ->
                assertEquals(oldTarget?.auto ?: emptyMap<String, String>(), plan.getValue(newTarget).auto)
                assertEquals(oldTarget?.unrecognized ?: emptyList<LocalUnrecognized>(), plan.getValue(newTarget).unrecognized)
            }
            for ((id, state) in plan) {
                if (id != s.backup.targetLedgerId) assertEquals(emptyList<LocalUnrecognized>(), state.unrecognized)
            }
            assertEquals(plan, RestorePlanner.localState(s.phone.shuffled(s.rnd), s.targetId, s.backup))
        }
    }
}
