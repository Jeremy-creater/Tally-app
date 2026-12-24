package app.tally.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 会话号：进程里不重复，而且一定大于页面现在拿着的号（进程重建后恢复出来的旧号可能比计数器还大）。 */
class FormSessionsTest {
    @Test
    fun `numbers never repeat even when every screen starts again from zero`() {
        val issued = List(1_000) { FormSessions.next(0) }
        assertEquals(issued.size, issued.toSet().size)
        assertTrue(issued.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun `a restored number larger than the counter is never handed out again`() {
        val restored = FormSessions.next(0) + 500
        val next = FormSessions.next(restored)
        assertTrue(next > restored)
        assertTrue(FormSessions.next(0) > next)
    }
}
