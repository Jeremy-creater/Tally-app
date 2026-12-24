package app.tally.core.stats

import app.tally.core.entry.EntryType
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.set

/** 属性测试用的随机账目生成器。生成后统一按位置重编 id，保证 id 不重复。 */
object Gen {
    val YEAR_2026: LongRange = FDec.at(2026, 1, 1, 0, 0) until FDec.at(2027, 1, 1, 0, 0)

    fun entries(
        categoryIds: List<Long>,
        times: LongRange = YEAR_2026,
        size: IntRange = 0..200,
        tags: List<String> = listOf("旅行", "日本", "学习", "家"),
    ): Arb<List<StatEntry>> = Arb.list(
        Arb.bind(
            Arb.enum<EntryType>(),
            Arb.long(1L..1_000_000_000L),
            Arb.element(categoryIds),
            Arb.long(times),
            Arb.set(Arb.element(tags), 0..3),
        ) { type, cents, cat, at, ts -> StatEntry(0, type, cents, cat, at, "", ts) },
        size,
    ).map { list -> list.mapIndexed { i, e -> e.copy(id = i + 1L) } }
}
