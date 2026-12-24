package app.tally.core.recurring

import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M6-10.06：几本账本共用一个闹钟的依据——把两本账本的周期账合在一起算下一次闹钟，
 * 等于各自算出的下一次里早的那个（两边都没有就是没有）。
 */
class AlarmPlannerUnionTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val base = d("2026-01-01")

    private val rule = arbitrary {
        val start = base.plusDays(Arb.long(0L, 900L).bind())
        val handled = if (Arb.boolean().bind()) start.plusDays(Arb.long(-30L, 400L).bind()) else null
        RecurrenceState(Arb.enum<Frequency>().bind(), start, handled, handled, Arb.boolean().bind())
    }

    @Test
    fun `M6-10_06 next over the union of two ledgers' rules is the earlier of their nexts`() {
        runBlocking {
            checkAll(1000, Arb.list(rule, 0..5), Arb.list(rule, 0..5), Arb.int(0, 364 * 24 * 3600)) { a, b, seconds ->
                val now = base.atStartOfDay(shanghai).toInstant().plusSeconds(seconds.toLong())
                val expected = listOfNotNull(AlarmPlanner.next(a, now, shanghai), AlarmPlanner.next(b, now, shanghai)).minOrNull()
                assertEquals("$a | $b | $now", expected, AlarmPlanner.next(a + b, now, shanghai))
                // 合并的顺序无关
                assertEquals(expected, AlarmPlanner.next(b + a, now, shanghai))
            }
        }
    }
}
