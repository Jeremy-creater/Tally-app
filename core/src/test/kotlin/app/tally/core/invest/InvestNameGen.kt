package app.tally.core.invest

import kotlin.random.Random

/** Test-only generator for the M7-7.03 name laws (shared by the WI-7 name tests). Independent of the code under test. */
internal object InvestNameGen {
    private val pads = listOf(" ", "\t", "　")
    private val cjk = listOf("组", "合", "美", "股", "币", "核", "心")
    private val ascii = listOf("a", "B", "c", "Z", "e", "t", "F", "1", "9", "-")
    private val emoji = listOf("🐷", "📈", "💰")

    fun cp(s: String): Int = s.codePointCount(0, s.length)

    fun pad(rnd: Random): String = buildString { repeat(rnd.nextInt(0, 4)) { append(pads.random(rnd)) } }

    /** 0..[maxCore] code points of CJK, ASCII and emoji; never starts or ends with whitespace. */
    fun core(rnd: Random, maxCore: Int): String = buildString {
        repeat(rnd.nextInt(0, maxCore + 1)) {
            append(
                when (rnd.nextInt(3)) {
                    0 -> cjk.random(rnd)
                    1 -> ascii.random(rnd)
                    else -> emoji.random(rnd)
                },
            )
        }
    }

    /** The same text with each ASCII letter's case flipped at random. */
    fun caseVariant(rnd: Random, s: String): String = buildString {
        for (c in s) append(if (c in 'a'..'z' || c in 'A'..'Z') (if (rnd.nextBoolean()) c.uppercaseChar() else c.lowercaseChar()) else c)
    }

    data class Sample(val raw: String, val core: String, val others: Map<Long, String>, val selfId: Long?)

    /**
     * raw = pad + core + pad. Others are stored (valid) names: trimmed, 1..[max] code points, unique ignoring case;
     * some are case variants of core. selfId is null or one of the others' ids.
     */
    fun sample(seed: Long, max: Int): Sample {
        val rnd = Random(seed)
        val core = core(rnd, max + 4)
        val raw = pad(rnd) + core + pad(rnd)
        val others = linkedMapOf<Long, String>()
        var id = 1L
        repeat(rnd.nextInt(0, 5)) {
            val candidate = if (core.isNotEmpty() && rnd.nextInt(3) == 0) caseVariant(rnd, core) else core(rnd, max)
            if (candidate.isNotEmpty() && cp(candidate) <= max && others.values.none { it.equals(candidate, true) }) {
                others[id] = candidate
            }
            id++
        }
        val selfId = if (others.isEmpty() || rnd.nextBoolean()) null else others.keys.random(rnd)
        return Sample(raw, core, others, selfId)
    }
}
