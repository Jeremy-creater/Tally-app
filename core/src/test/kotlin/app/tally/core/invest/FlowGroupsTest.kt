package app.tally.core.invest

import app.tally.core.invest.TradeType.BUY
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.time.Instant
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** WI-18：流水按月分组（账本时区的自然月），整体顺序是 (时间倒序, id 倒序)。 */
class FlowGroupsTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private lateinit var defaultZone: TimeZone

    // 默认时区换成 UTC：分组必须按传入的账本时区，不能按手机默认时区
    @Before
    fun useUtcDefault() {
        defaultZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.UTC))
    }

    @After
    fun restoreDefault() = TimeZone.setDefault(defaultZone)

    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun trade(id: Long, millis: Long) = Trade(id, 1, BUY, millis, 100_000_000, 1_000_000, 0)

    @Test
    fun `the month is the ledger zone's month, and a shared minute puts the higher id first`() {
        val lastOfNovember = trade(1, at("2026-11-30T23:59")) // UTC 11-30
        val firstOfDecember = trade(2, at("2026-12-01T00:00")) // UTC 11-30
        val sameMinute = trade(3, at("2026-12-01T00:00"))
        val lastYear = trade(4, at("2025-12-31T23:59"))

        assertEquals(
            listOf(
                FlowGroup(YearMonth.of(2026, 12), listOf(sameMinute, firstOfDecember)),
                FlowGroup(YearMonth.of(2026, 11), listOf(lastOfNovember)),
                FlowGroup(YearMonth.of(2025, 12), listOf(lastYear)),
            ),
            FlowGroups.of(listOf(lastYear, firstOfDecember, lastOfNovember, sameMinute), zone),
        )
    }

    @Test
    fun `no trades means no groups`() {
        assertEquals(emptyList<FlowGroup>(), FlowGroups.of(emptyList(), zone))
    }

    /** 2025-11 .. 2026-12 每个月头前后一分钟，加上任意时刻；时间从小池子里取，经常撞同一分钟。 */
    private fun generated(rnd: Random): List<Trade> {
        val boundaries = (0L..14L).flatMap { m ->
            val start = LocalDateTime.of(2025, 11, 1, 0, 0).plusMonths(m).atZone(zone).toInstant().toEpochMilli()
            listOf(start - 60_000, start, start + 60_000)
        }.filter { it >= at("2025-11-01T00:00") }
        val from = at("2025-11-01T00:00") / 60_000
        val to = at("2026-12-31T23:59") / 60_000
        val pool = List(rnd.nextInt(1, 25)) {
            if (rnd.nextBoolean()) boundaries[rnd.nextInt(boundaries.size)] else rnd.nextLong(from, to + 1) * 60_000
        }
        val n = rnd.nextInt(0, 81)
        val ids = (1L..200L).shuffled(rnd).take(n)
        return ids.map { trade(it, pool[rnd.nextInt(pool.size)]) }
    }

    @Test
    fun `M7-18_05 the groups are a total order with contiguous month groups`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed)
            val trades = generated(rnd)
            val groups = FlowGroups.of(trades, zone)

            // 独立写出的期望顺序：时间倒序，同一分钟 id 倒序
            val expected = trades.sortedWith { a, b ->
                if (a.occurredAt != b.occurredAt) b.occurredAt.compareTo(a.occurredAt) else b.id.compareTo(a.id)
            }
            assertEquals("seed $seed", expected, groups.flatMap { it.trades })
            for (g in groups) {
                assertTrue("seed $seed: empty group ${g.month}", g.trades.isNotEmpty())
                for (t in g.trades) {
                    assertEquals("seed $seed id ${t.id}", YearMonth.from(Instant.ofEpochMilli(t.occurredAt).atZone(zone)), g.month)
                }
            }
            assertTrue("seed $seed: months strictly decreasing", groups.zipWithNext().all { (a, b) -> a.month > b.month })
            assertEquals("seed $seed", trades.size, groups.sumOf { it.trades.size })
            assertEquals("seed $seed: input order does not matter", groups, FlowGroups.of(trades.shuffled(rnd), zone))
        }
    }
}
