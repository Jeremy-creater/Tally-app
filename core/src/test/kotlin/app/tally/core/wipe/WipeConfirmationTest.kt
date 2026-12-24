package app.tally.core.wipe

import app.tally.core.wipe.WipeConfirmation.FirstConfirmed
import app.tally.core.wipe.WipeConfirmation.Idle
import app.tally.core.wipe.WipeConfirmation.Ready
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 一键清空的两步确认：先在第一步点“继续”，再输入“清空”（前后空白不算）才算准备好；任何时候取消都回到起点。
 * Law：只有“继续”之后（中间没有取消）最后一次输入去掉首尾空白正好是“清空”时才是 Ready。
 */
class WipeConfirmationTest {
    private val first: WipeConfirmation = Idle.confirmFirst()

    @Test
    fun `W10-01 from step 2, the phrase with surrounding whitespace is accepted`() {
        assertEquals(FirstConfirmed, first)
        for (s in listOf("清空", " 清空 ", "清空\n", "　清空")) {
            assertEquals("input <$s>", Ready, first.submit(s))
        }
    }

    @Test
    fun `W10-02 near misses stay at step 2 and step 1 cannot be skipped`() {
        for (s in listOf("清 空", "清空了", "", "清除", "qingkong", "清")) {
            assertEquals("input <$s>", FirstConfirmed, first.submit(s))
        }
        assertEquals(Idle, Idle.submit("清空"))
    }

    @Test
    fun `W10-03 cancel from every state returns to Idle`() {
        val ready = first.submit("清空")
        assertEquals(Ready, ready)
        for (s in listOf(Idle, first, ready)) {
            assertEquals("cancel from $s", Idle, s.cancel())
        }
    }

    @Test
    fun `editing the text away from the phrase leaves Ready`() {
        assertEquals(FirstConfirmed, first.submit("清空").submit("清"))
    }

    private val whitespace = Arb.list(Arb.element(" ", "\t", "\n", "　"), 0..3).map { it.joinToString("") }
    private val padded = Arb.bind(whitespace, whitespace) { a, b -> a + "清空" + b }
    private val anyText = Arb.choice(Arb.string(0..6), padded, Arb.element("清", "清空了", "清 空", ""))

    @Test
    fun `W10-04 from step 2, Ready exactly when the trimmed text is the phrase`() = runBlocking<Unit> {
        checkAll(1000, Arb.choice(Arb.string(), padded)) { s ->
            val expected = if (s.trim() == "清空") Ready else FirstConfirmed
            assertEquals("input <$s>", expected, first.submit(s))
        }
    }

    private sealed interface Event {
        data object ConfirmFirst : Event
        data object Cancel : Event
        data class Submit(val text: String) : Event
    }

    private val event: Arb<Event> = Arb.choice(
        Arb.constant(Event.ConfirmFirst),
        Arb.constant(Event.Cancel),
        anyText.map { Event.Submit(it) },
    )

    @Test
    fun `W10-05 law - no event sequence reaches Ready without step 1 then the phrase, and cancel always resets`() = runBlocking<Unit> {
        checkAll(1000, Arb.list(event, 0..20)) { events ->
            val end = events.fold(Idle as WipeConfirmation) { s, e ->
                when (e) {
                    Event.ConfirmFirst -> s.confirmFirst()
                    Event.Cancel -> s.cancel()
                    is Event.Submit -> s.submit(e.text)
                }
            }
            // 只看最后一次取消之后的事件。
            val tail = events.drop(events.indexOfLast { it == Event.Cancel } + 1)
            val firstConfirm = tail.indexOfFirst { it == Event.ConfirmFirst }
            val expected = when {
                firstConfirm < 0 -> Idle
                (tail.drop(firstConfirm).filterIsInstance<Event.Submit>().lastOrNull()?.text?.trim()) == "清空" -> Ready
                else -> FirstConfirmed
            }
            assertEquals("events $events", expected, end)
        }
    }
}
