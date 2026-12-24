package app.tally.core.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerDefaultsTest {

    @Test
    fun `M6-2_05 the seed ledger is 生活账本, cashbook, green`() {
        val seed = LedgerDefaults.seed
        assertEquals(1L, seed.id)
        assertEquals("生活账本", seed.name)
        assertEquals(LedgerType.CASHBOOK, seed.type)
        assertEquals(LedgerPalette.colors[0].key, seed.colorKey)
        assertTrue("seed icon must be a known icon key", LedgerIcons.all.any { it.key == seed.iconKey })
        assertEquals(LedgerDefaults.icon(LedgerType.CASHBOOK), seed.iconKey)
        assertEquals(LedgerNameResult.Ok(seed.name), LedgerName.validate(seed.name, emptyMap()))
    }

    @Test
    fun `M6-2_06 investment base currency defaults to CNY and every type has a known default icon`() {
        assertEquals("CNY", LedgerDefaults.baseCurrency)
        val known = LedgerIcons.all.map { it.key }.toSet()
        for (t in LedgerType.entries) {
            assertTrue("default icon for $t must be known", LedgerDefaults.icon(t) in known)
        }
    }
}
