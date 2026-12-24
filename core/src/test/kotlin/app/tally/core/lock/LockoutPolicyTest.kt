package app.tally.core.lock

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 密码错误等待（F6-4）。时间是“第几次开机 + 开机后过了多少毫秒”，由调用方传入。
 * Law：等待时长随连续错误次数单调不减、最多 15 分钟；同一次开机里剩余时间只减不增；等待中不接受任何尝试。
 */
class LockoutPolicyTest {
    private fun at(elapsed: Long, boot: String = "1") = BootTime(boot, elapsed)

    /** 从零开始连错 [n] 次，每次都等上一轮结束。返回状态和最后一次错的时间。 */
    private fun afterFailures(n: Int, boot: String = "1"): Pair<LockoutState, Long> {
        var s = LockoutState()
        var t = 10_000L
        repeat(n) {
            t += LockoutPolicy.remainingMs(s, at(t, boot))
            s = requireNotNull(LockoutPolicy.tryAttempt(s, at(t, boot)))
        }
        return s to t
    }

    @Test
    fun `M211-01 wait tiers`() {
        val expected = mapOf(0 to 0L, 1 to 0L, 2 to 0L, 3 to 0L, 4 to 0L, 5 to 30_000L, 6 to 60_000L, 7 to 300_000L, 8 to 900_000L, 9 to 900_000L, 1000 to 900_000L, Int.MAX_VALUE to 900_000L)
        assertEquals(expected, expected.keys.associateWith { LockoutPolicy.waitMs(it) })
    }

    @Test
    fun `M211-01 expiry boundary`() {
        val (s, t) = afterFailures(5)
        assertEquals(30_000L, LockoutPolicy.remainingMs(s, at(t)))
        assertEquals(1L, LockoutPolicy.remainingMs(s, at(t + 29_999)))
        assertNull(LockoutPolicy.tryAttempt(s, at(t + 29_999)))
        assertEquals(0L, LockoutPolicy.remainingMs(s, at(t + 30_000)))
        assertEquals(6, LockoutPolicy.tryAttempt(s, at(t + 30_000))?.failures)
    }

    private sealed interface Op {
        data object Attempt : Op
        data class Advance(val ms: Long) : Op
        data object Reboot : Op
    }

    private val ops: Arb<List<Op>> = Arb.list(
        Arb.choice(
            Arb.boolean().map { Op.Attempt },
            Arb.boolean().map { Op.Attempt },
            Arb.long(0L..1_000_000L).map { Op.Advance(it) },
            Arb.int(0..9).map { if (it == 0) Op.Reboot else Op.Advance(it * 1000L) },
        ),
        0..60,
    )

    @Test
    fun `M211-02 any sequence of attempts, waiting and reboots keeps the law`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), ops) { list ->
            var s = LockoutState()
            var boot = 1
            var t = 5_000L
            var counted = 0
            for (op in list) {
                val now = BootTime(boot.toString(), t)
                s = LockoutPolicy.observe(s, now)
                val before = LockoutPolicy.remainingMs(s, now)
                assertTrue(before in 0..LockoutPolicy.waitMs(counted))
                when (op) {
                    Op.Attempt -> {
                        val next = LockoutPolicy.tryAttempt(s, now)
                        if (before > 0) {
                            assertNull(next)
                            assertEquals(before, LockoutPolicy.remainingMs(s, now))
                        } else {
                            s = requireNotNull(next)
                            counted++
                            assertEquals(LockoutPolicy.waitMs(counted), LockoutPolicy.remainingMs(s, now))
                        }
                    }
                    is Op.Advance -> {
                        t += op.ms
                        val later = BootTime(boot.toString(), t)
                        assertEquals(maxOf(0L, before - op.ms), LockoutPolicy.remainingMs(s, later))
                    }
                    Op.Reboot -> {
                        boot++
                        t = 100L
                        // 重启后这一档重新计满
                        assertEquals(LockoutPolicy.waitMs(counted), LockoutPolicy.remainingMs(s, BootTime(boot.toString(), t)))
                    }
                }
                assertEquals(counted, s.failures)
            }
        }
    }

    @Test
    fun `M211-03 a reboot restarts the full wait even when elapsed time is larger, and it can still be served`() {
        val (s, t) = afterFailures(5)
        assertEquals(10_000L, t)
        for (elapsed in listOf(50_000L, 1_000L)) {
            val now = at(elapsed, boot = "2")
            val seen = LockoutPolicy.observe(s, now)
            assertEquals(30_000L, LockoutPolicy.remainingMs(seen, now))
            assertEquals(1L, LockoutPolicy.remainingMs(seen, at(elapsed + 29_999, "2")))
            assertEquals(0L, LockoutPolicy.remainingMs(seen, at(elapsed + 30_000, "2")))
        }
    }

    @Test
    fun `M211-03 elapsed time going backwards under the same boot id also restarts the wait`() {
        val (s, _) = afterFailures(5)
        val seen = LockoutPolicy.observe(s, at(500))
        assertEquals(30_000L, LockoutPolicy.remainingMs(seen, at(500)))
        assertEquals(0L, LockoutPolicy.remainingMs(seen, at(30_500)))
    }

    @Test
    fun `the stored form round-trips and unreadable text counts as no failures`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), Arb.int(1..1_000_000), Arb.long(0L..Long.MAX_VALUE), Arb.int(-1..100_000)) { n, start, boot ->
            val s = LockoutState(n, boot.toString(), start)
            assertEquals(s, LockoutState.decode(s.encode()))
        }
        for (bad in listOf(null, "", "x", "5", "5:abc:1", "-1:0:1", "5:-3:1", "99999999999999999999:0:1")) {
            assertEquals("<$bad>", LockoutState(), LockoutState.decode(bad))
        }
    }
}
