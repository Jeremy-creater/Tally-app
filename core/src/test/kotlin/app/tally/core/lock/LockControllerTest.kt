package app.tally.core.lock

import app.tally.core.lock.LockState.Locked
import app.tally.core.lock.LockState.Unlocked
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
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
 * 应用锁的状态机。时间由调用方传入（假时钟），超时 60_000 毫秒。
 * Law：关闭时永远 Unlocked；开启且已解锁时，一次“切到后台→回到前台”的间隔 d 满足 d > 60_000 或 d < 0（时钟倒退）时上锁，
 * 否则不变；Locked 只能通过 unlock() 离开。
 */
class LockControllerTest {
    private val validHash = PinHasher(1000, saltSource = { ByteArray(16) { it.toByte() } }).hash("123456")

    private fun unlockedEnabled() = LockController(enabled = true).also { it.unlock() }

    @Test
    fun `W11-09 enabled app starts locked and unlock opens it`() {
        val c = LockController(enabled = true)
        c.onStart()
        assertEquals(Locked, c.state)
        c.unlock()
        assertEquals(Unlocked, c.state)
    }

    @Test
    fun `W11-10 exactly 60 s away stays unlocked, 60_001 ms locks`() {
        val a = unlockedEnabled()
        a.onBackground(1_000_000)
        a.onForeground(1_060_000)
        assertEquals(Unlocked, a.state)

        val b = unlockedEnabled()
        b.onBackground(1_000_000)
        b.onForeground(1_060_001)
        assertEquals(Locked, b.state)
    }

    @Test
    fun `W11-11 clock going backwards locks`() {
        val c = unlockedEnabled()
        c.onBackground(1_000_000)
        c.onForeground(999_999)
        assertEquals(Locked, c.state)
    }

    @Test
    fun `W11-12 a short absence does not unlock a locked app`() {
        val c = LockController(enabled = true)
        assertEquals(Locked, c.state)
        c.onBackground(0)
        c.onForeground(1_000)
        assertEquals(Locked, c.state)
    }

    @Test
    fun `W11-13 repeated foreground does not measure from a stale background`() {
        val c = unlockedEnabled()
        c.onBackground(0)
        c.onForeground(30_000)
        c.onForeground(120_000)
        assertEquals(Unlocked, c.state)

        val d = unlockedEnabled()
        d.onForeground(5_000_000)
        assertEquals(Unlocked, d.state)
    }

    private sealed interface Ev
    private data object Start : Ev
    private data class Bg(val t: Long) : Ev
    private data class Fg(val t: Long) : Ev
    private data object Unlock : Ev

    private val time = Arb.long(-200_000L..400_000L)
    private val event: Arb<Ev> = Arb.choice(
        Arb.constant(Start),
        time.map { Bg(it) },
        time.map { Fg(it) },
        Arb.constant(Unlock),
    )
    private val events = Arb.list(event, 0..30)

    private fun apply(c: LockController, e: Ev) = when (e) {
        Start -> c.onStart()
        is Bg -> c.onBackground(e.t)
        is Fg -> c.onForeground(e.t)
        Unlock -> c.unlock()
    }

    @Test
    fun `W11-14 property - a disabled lock is always unlocked`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), events) { list ->
            val c = LockController(enabled = false)
            assertEquals(Unlocked, c.state)
            for (e in list) {
                apply(c, e)
                assertEquals("after $e in $list", Unlocked, c.state)
            }
        }
    }

    @Test
    fun `W11-15 property - enabled lock follows the gap rule and leaves Locked only via unlock`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.bind(Arb.choice(Arb.constant(true), Arb.constant(false)), events) { u, l -> u to l }) { (startUnlocked, list) ->
            val c = LockController(enabled = true)
            if (startUnlocked) c.unlock()
            // 参照模型：记下“最早一次进后台”的时间，回到前台或重新启动时清掉
            var pendingBg: Long? = null
            for (e in list) {
                val before = c.state
                apply(c, e)
                val after = c.state
                val expected = when (e) {
                    Start -> Locked
                    Unlock -> Unlocked
                    is Bg -> before
                    is Fg -> {
                        val bg = pendingBg
                        if (before == Unlocked && bg != null && (e.t - bg > 60_000 || e.t - bg < 0)) Locked else before
                    }
                }
                assertEquals("after $e (before=$before) in $list", expected, after)
                if (before == Locked && e != Unlock) assertEquals(Locked, after)
                when (e) {
                    Start, is Fg -> pendingBg = null
                    is Bg -> if (pendingBg == null) pendingBg = e.t
                    Unlock -> {}
                }
            }
            assertTrue(c.enabled)
        }
    }

    @Test
    fun `W11-16 enabling needs a PIN hash, disabling needs the app unlocked`() {
        val c = LockController(enabled = false)
        assertEquals(LockOutcome.PinRequired, c.enable(null))
        assertFalse(c.enabled)
        assertEquals(LockOutcome.PinRequired, c.enable(""))
        assertFalse(c.enabled)
        // 追加：不是合法存储串的“哈希”也不行（否则以后永远解不开）
        assertEquals(LockOutcome.PinRequired, c.enable("123456"))
        assertFalse(c.enabled)
        assertEquals(Unlocked, c.state)

        assertEquals(LockOutcome.Ok, c.enable(validHash))
        assertTrue(c.enabled)
        assertEquals(Unlocked, c.state)

        c.onStart()
        assertEquals(Locked, c.state)
        assertEquals(LockOutcome.MustUnlockFirst, c.disable())
        assertTrue(c.enabled)
        assertEquals(Locked, c.state)

        c.unlock()
        assertEquals(LockOutcome.Ok, c.disable())
        assertFalse(c.enabled)
        assertEquals(Unlocked, c.state)
        c.onStart()
        assertEquals(Unlocked, c.state)
    }

    @Test
    fun `enabling with a null or empty hash is refused and leaves the lock off`() {
        for (h in listOf<String?>(null, "")) {
            val c = LockController(enabled = false)
            assertEquals(LockOutcome.PinRequired, c.enable(h))
            assertFalse(c.enabled)
            assertEquals(Unlocked, c.state)
        }
    }
}
