package app.tally.core.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LedgerTypeTest {

    @Test
    fun `M6-1_01 every type round-trips through its stored text`() {
        assertEquals(2, LedgerType.entries.size)
        for (t in LedgerType.entries) {
            assertEquals(t, LedgerType.decode(t.encode()))
        }
        assertEquals(2, LedgerType.entries.map { it.encode() }.toSet().size)
    }

    @Test
    fun `M6-1_02 unknown stored text is rejected, not mapped to a default`() {
        for (text in listOf("", "cashbook", "STOCK")) {
            assertNull("'$text' must not decode", LedgerType.decode(text))
        }
    }
}
