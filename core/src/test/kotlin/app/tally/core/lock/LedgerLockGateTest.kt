package app.tally.core.lock

import app.tally.core.lock.LockState.Locked
import app.tally.core.lock.LockState.Unlocked
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 投资账本密码的闸门（纯逻辑，不带时间）。
 * Law：(L1) 关着锁的账本永远 Unlocked。(L2) 开着锁的账本只有在最近一次 load / 冷启动 / enter(id) /
 * 未被“自家跳转标记”豁免的后台→前台之后又 unlock(id)（或从里面把锁打开）才是 Unlocked。
 * (L3) 一次 markOwnLaunch 最多豁免一轮后台→前台。G-14 用下面的参考模型逐步对照，G-15 不依赖模型。
 */
class LedgerLockGateTest {

    private fun gate(vararg locked: Long) = LedgerLockGate().also { it.load(locked.toSet()) }

    @Test
    fun `G-01 load locks exactly the lock-on ids`() {
        val g = gate(2, 3)
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
        assertEquals(Unlocked, g.state(1))
        assertEquals(Unlocked, g.state(4))
        assertEquals(setOf(2L, 3L), g.lockedIds)
    }

    @Test
    fun `G-02 unlock opens only that id`() {
        val g = gate(2, 3)
        g.unlock(2)
        assertEquals(Unlocked, g.state(2))
        assertEquals(Locked, g.state(3))
    }

    @Test
    fun `G-03 entering or re-entering a lock-on ledger locks it`() {
        val g = gate(2)
        g.enter(2); g.unlock(2); g.enter(5); g.enter(2)
        assertEquals(Locked, g.state(2))
        assertEquals(Unlocked, g.state(5))

        val h = gate(2)
        h.unlock(2); h.enter(2)
        assertEquals(Locked, h.state(2))
    }

    @Test
    fun `G-04 fresh launch locks every lock-on ledger`() {
        val g = gate(2, 3)
        g.unlock(2); g.unlock(3); g.onFreshLaunch()
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
    }

    @Test
    fun `G-05 any background-foreground cycle re-locks with no time rule`() {
        val g = gate(2, 3)
        g.unlock(2); g.onBackground(); g.onForeground()
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
    }

    @Test
    fun `G-06 own-launch marker spares exactly one cycle`() {
        val g = gate(2)
        g.unlock(2); g.markOwnLaunch(); g.onBackground(); g.onForeground()
        assertEquals(Unlocked, g.state(2))
        g.onBackground(); g.onForeground()
        assertEquals(Locked, g.state(2))
    }

    @Test
    fun `G-07 the marker is used up by any intervening non-background event`() {
        val cases: List<Pair<String, (LedgerLockGate) -> Unit>> = listOf(
            "unlock(2)" to { g -> g.unlock(2) },
            "enter(4)" to { g -> g.enter(4) },
            "onForeground() without background" to { g -> g.onForeground() },
            "setLocked(7, true)" to { g -> g.setLocked(7, true) },
            "setLocked(7, false)" to { g -> g.setLocked(7, false) },
            "ownLaunchReturned()" to { g -> g.ownLaunchReturned() },
        )
        for ((name, x) in cases) {
            val g = gate(2)
            g.unlock(2); g.markOwnLaunch(); x(g); g.onBackground(); g.onForeground()
            assertEquals("after $name", Locked, g.state(2))
        }
    }

    @Test
    fun `A-4 core - the launcher result returning clears the marker so the next cycle re-locks`() {
        val g = gate(2, 3)
        g.unlock(2); g.unlock(3)
        g.markOwnLaunch(); g.ownLaunchReturned(); g.onBackground(); g.onForeground()
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
    }

    @Test
    fun `AMD-1 a launcher result delivered while a background is pending still spares that one cycle`() {
        val g = gate(2, 3)
        g.unlock(2); g.unlock(3)
        g.markOwnLaunch(); g.onBackground(); g.ownLaunchReturned(); g.onForeground()
        assertEquals(Unlocked, g.state(2))
        assertEquals(Unlocked, g.state(3))
        // 标记在这一轮的 onForeground 用掉：下一轮普通的后台→前台照常上锁
        g.onBackground(); g.onForeground()
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
    }

    @Test
    fun `G-08 several onBackground calls make one cycle and onForeground alone does not re-lock`() {
        val g = gate(2)
        g.unlock(2); g.onForeground()
        assertEquals("(a)", Unlocked, g.state(2))
        g.onBackground(); g.onBackground(); g.onForeground()
        assertEquals("(b)", Locked, g.state(2))

        val h = gate(2)
        h.unlock(2); h.markOwnLaunch(); h.onBackground(); h.onBackground(); h.onForeground()
        assertEquals("(c)", Unlocked, h.state(2))
    }

    @Test
    fun `G-09 turning the lock on from inside keeps the ledger open until the next entry`() {
        val g = gate()
        g.enter(4); g.setLocked(4, true)
        assertEquals(Unlocked, g.state(4))
        assertEquals(setOf(4L), g.lockedIds)
        g.enter(5); g.enter(4)
        assertEquals(Locked, g.state(4))
    }

    @Test
    fun `G-10 setLocked on for a ledger already Locked does not open it`() {
        val g = gate(2)
        g.setLocked(2, true)
        assertEquals(Locked, g.state(2))
    }

    @Test
    fun `G-11 turning the lock off makes the ledger permanently Unlocked`() {
        val g = gate(2, 3)
        val steps: List<Pair<String, () -> Unit>> = listOf(
            "setLocked(2,false)" to { g.setLocked(2, false) },
            "enter(2)" to { g.enter(2) },
            "onFreshLaunch" to { g.onFreshLaunch() },
            "onBackground" to { g.onBackground() },
            "onForeground" to { g.onForeground() },
        )
        for ((name, step) in steps) {
            step()
            assertEquals("2 after $name", Unlocked, g.state(2))
            assertEquals("3 after $name", Locked, g.state(3))
            assertEquals("ids after $name", setOf(3L), g.lockedIds)
        }
    }

    @Test
    fun `G-12 clearAll leaves every ledger Unlocked and lock-off`() {
        val g = gate(2, 3)
        val steps: List<Pair<String, () -> Unit>> = listOf(
            "clearAll" to { g.clearAll() },
            "enter(2)" to { g.enter(2) },
            "onFreshLaunch" to { g.onFreshLaunch() },
            "onBackground" to { g.onBackground() },
            "onForeground" to { g.onForeground() },
        )
        for ((name, step) in steps) {
            step()
            assertEquals("ids after $name", emptySet<Long>(), g.lockedIds)
            assertEquals("2 after $name", Unlocked, g.state(2))
            assertEquals("3 after $name", Unlocked, g.state(3))
        }
    }

    @Test
    fun `G-13 empty load and extreme ids`() {
        val g = gate()
        g.enter(Long.MAX_VALUE); g.onFreshLaunch()
        assertEquals(Unlocked, g.state(1))
        assertEquals(Unlocked, g.state(Long.MAX_VALUE))
        g.load(setOf(Long.MAX_VALUE))
        assertEquals(Locked, g.state(Long.MAX_VALUE))
    }

    @Test
    fun `A-2 core - ledger content is visible only when the gate is Unlocked for the current id`() {
        val cur = 7L
        val table: List<Pair<LedgerGate, Boolean>> = listOf(
            LedgerGate.Loading to false,
            LedgerGate.Locked(cur) to false,
            LedgerGate.Locked(8L) to false,
            LedgerGate.Unlocked(8L) to false,
            LedgerGate.Unlocked(cur) to true,
        )
        for ((g, expected) in table) assertEquals("gate=$g", expected, ledgerContentVisible(cur, g))
    }

    // ---------- 参考模型（测试矩阵里的 oracle） ----------

    private sealed interface Ev {
        data class Enter(val id: Long) : Ev
        data class Unlock(val id: Long) : Ev
        data class SetLocked(val id: Long, val on: Boolean) : Ev
        data object FreshLaunch : Ev
        data object Background : Ev
        data object Foreground : Ev
        data object MarkOwnLaunch : Ev
        data object OwnLaunchReturned : Ev
        data object ClearAll : Ev
        data object AppRelocked : Ev
    }

    private class Model(initial: Set<Long>) {
        val on = initial.toMutableSet()
        val open = mutableSetOf<Long>()
        var marker = false
        var pendingBg = false

        fun apply(e: Ev) {
            when (e) {
                is Ev.Enter -> { open -= e.id; marker = false }
                Ev.Background -> pendingBg = true
                Ev.Foreground -> { if (pendingBg && !marker) open.clear(); marker = false; pendingBg = false }
                Ev.MarkOwnLaunch -> marker = true
                // 计划修订（WI-12）：结果在“已切到后台、还没回到前台”时送到，标记照样豁免这一轮，到 onForeground 才用掉
                Ev.OwnLaunchReturned -> if (!pendingBg) marker = false
                is Ev.Unlock -> { if (e.id in on) open += e.id; marker = false }
                is Ev.SetLocked -> {
                    if (e.on) { if (e.id !in on) { on += e.id; open += e.id } } else { on -= e.id; open -= e.id }
                    marker = false
                }
                Ev.FreshLaunch -> { open.clear(); marker = false; pendingBg = false }
                Ev.ClearAll -> { on.clear(); open.clear(); marker = false }
                // WI-18 Fix A：应用锁重新锁上 ⇒ 开着锁的账本全部重新锁上、标记作废（后台记录不动）
                Ev.AppRelocked -> { open.clear(); marker = false }
            }
        }

        fun state(id: Long) = if (id !in on || id in open) Unlocked else Locked
    }

    private fun LedgerLockGate.apply(e: Ev) = when (e) {
        is Ev.Enter -> enter(e.id)
        is Ev.Unlock -> unlock(e.id)
        is Ev.SetLocked -> setLocked(e.id, e.on)
        Ev.FreshLaunch -> onFreshLaunch()
        Ev.Background -> onBackground()
        Ev.Foreground -> onForeground()
        Ev.MarkOwnLaunch -> markOwnLaunch()
        Ev.OwnLaunchReturned -> ownLaunchReturned()
        Ev.ClearAll -> clearAll()
        Ev.AppRelocked -> onAppRelocked()
    }

    private val ids = Arb.long(1L..4L)
    private val event: Arb<Ev> = Arb.choice(
        ids.map { Ev.Enter(it) },
        ids.map { Ev.Unlock(it) },
        Arb.bind(ids, Arb.boolean()) { id, on -> Ev.SetLocked(id, on) },
        Arb.constant(Ev.FreshLaunch),
        Arb.constant(Ev.Background),
        Arb.constant(Ev.Foreground),
        Arb.constant(Ev.MarkOwnLaunch),
        Arb.constant(Ev.OwnLaunchReturned),
        Arb.constant(Ev.ClearAll),
    )
    private val events = Arb.list(event, 0..40)
    private val initial = Arb.list(ids, 0..4).map { it.toSet() }

    @Test
    fun `G-14 property - the gate matches the oracle model for any event sequence`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261222, iterations = 500), initial, events) { start, list ->
            val g = LedgerLockGate().also { it.load(start) }
            val m = Model(start)
            for (id in 1L..4L) assertEquals("load=$start id=$id", m.state(id), g.state(id))
            list.forEachIndexed { i, e ->
                g.apply(e); m.apply(e)
                val prefix = "load=$start events=${list.take(i + 1)}"
                for (id in 1L..4L) assertEquals("$prefix id=$id", m.state(id), g.state(id))
                assertEquals(prefix, m.on.toSet(), g.lockedIds)
            }
        }
    }

    @Test
    fun `G-15 property - safety without unlock, model-free`(): Unit = runBlocking {
        val withK = Arb.bind(initial, ids) { s, k -> (s + k) to k }
        checkAll(PropTestConfig(seed = 20261222, iterations = 500), withK, events) { (start, k), raw ->
            val list = raw.filterNot {
                (it is Ev.Unlock && it.id == k) || (it is Ev.SetLocked && it.id == k) || it == Ev.ClearAll
            }
            val g = LedgerLockGate().also { it.load(start) }
            assertEquals("k=$k after load", Locked, g.state(k))
            list.forEachIndexed { i, e ->
                g.apply(e)
                val prefix = "load=$start k=$k events=${list.take(i + 1)}"
                assertEquals(prefix, Locked, g.state(k))
                assertTrue(prefix, k in g.lockedIds)
                for (id in 1L..4L) if (id !in g.lockedIds) assertEquals("$prefix L1 id=$id", Unlocked, g.state(id))
            }
            assertFalse(g.lockedIds.isEmpty())
        }
    }

    // ---------- WI-18 Fix A：应用锁重新锁上时，账本锁全部重新锁上 ----------

    @Test
    fun `R-01 app relock during an own-launch trip re-locks every lock-on ledger`() {
        val g = gate(2, 3)
        g.unlock(2); g.unlock(3)
        g.markOwnLaunch(); g.onBackground(); g.ownLaunchReturned(); g.onAppRelocked(); g.onForeground()
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
    }

    @Test
    fun `R-02 app relock re-locks immediately, keeps lock-off ledgers open and the lock set unchanged`() {
        val g = gate(2, 3)
        g.unlock(2); g.unlock(3)
        g.onAppRelocked()
        assertEquals(Locked, g.state(2))
        assertEquals(Locked, g.state(3))
        assertEquals(Unlocked, g.state(4))
        assertEquals(setOf(2L, 3L), g.lockedIds)
        // 标记作废：relock 之后（前台）才 mark 的那一轮照常豁免，relock 之前的 mark 不再豁免
        g.unlock(2); g.markOwnLaunch(); g.onAppRelocked(); g.unlock(2); g.onBackground(); g.onForeground()
        assertEquals(Locked, g.state(2))
    }

    @Test
    fun `R-03 app relock on an empty gate and repeated relocks are harmless`() {
        val g = gate()
        g.onAppRelocked(); g.onAppRelocked()
        assertEquals(emptySet<Long>(), g.lockedIds)
        assertEquals(Unlocked, g.state(1))
        val h = gate(2)
        h.unlock(2); h.onAppRelocked(); h.onAppRelocked()
        assertEquals(Locked, h.state(2))
        h.unlock(2)
        assertEquals(Unlocked, h.state(2))
    }

    private val eventR: Arb<Ev> = Arb.choice(event, Arb.constant(Ev.AppRelocked), Arb.constant(Ev.Background))
    private val eventsR = Arb.list(eventR, 0..40)

    @Test
    fun `R-04 property - with app relocks the gate still matches the oracle model`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261223, iterations = 500), initial, eventsR) { start, list ->
            val g = LedgerLockGate().also { it.load(start) }
            val m = Model(start)
            list.forEachIndexed { i, e ->
                g.apply(e); m.apply(e)
                val prefix = "load=$start events=${list.take(i + 1)}"
                for (id in 1L..4L) assertEquals("$prefix id=$id", m.state(id), g.state(id))
                assertEquals(prefix, m.on.toSet(), g.lockedIds)
            }
        }
    }

    /**
     * 不依赖模型：一轮后台→前台结束时（上次 Foreground / FreshLaunch / load 之后有过 Background），
     * 往回跳过 Background / OwnLaunchReturned，碰到的第一个别的事件不是 markOwnLaunch（或者根本没有）⇒ 所有开着锁的账本都锁着。
     * 另外：AppRelocked 之后，直到下一个 Unlock / SetLocked，所有开着锁的账本都锁着。
     */
    @Test
    fun `R-05 property - model-free, an unexempted cycle and an app relock both lock every lock-on ledger`(): Unit = runBlocking {
        checkAll(PropTestConfig(seed = 20261223, iterations = 1000), initial, eventsR) { start, list ->
            val g = LedgerLockGate().also { it.load(start) }
            var sinceRelock = false
            list.forEachIndexed { i, e ->
                g.apply(e)
                val prefix = "load=$start events=${list.take(i + 1)}"
                when (e) {
                    Ev.AppRelocked -> sinceRelock = true
                    is Ev.Unlock, is Ev.SetLocked -> sinceRelock = false
                    else -> {}
                }
                if (sinceRelock) for (id in g.lockedIds) assertEquals("$prefix relock id=$id", Locked, g.state(id))
                if (e == Ev.Foreground) {
                    val before = list.take(i)
                    val j = before.indexOfLast { it != Ev.Background && it != Ev.OwnLaunchReturned }
                    val exempt = j >= 0 && before[j] == Ev.MarkOwnLaunch
                    val cycleStart = before.indexOfLast { it == Ev.Foreground || it == Ev.FreshLaunch }
                    val pending = Ev.Background in before.drop(cycleStart + 1)
                    if (pending && !exempt) {
                        for (id in g.lockedIds) assertEquals("$prefix cycle id=$id", Locked, g.state(id))
                    }
                }
            }
        }
    }
}
