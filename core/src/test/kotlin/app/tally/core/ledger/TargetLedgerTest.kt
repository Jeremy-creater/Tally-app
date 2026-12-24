package app.tally.core.ledger

import app.tally.core.ledger.LedgerType.CASHBOOK
import app.tally.core.ledger.LedgerType.INVESTMENT
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class TargetLedgerTest {

    @Test
    fun `M6-1_15 default and explicit targets`() {
        val ledgers = listOf(LedgerRef(1, CASHBOOK, 0), LedgerRef(2, CASHBOOK, 1))
        assertEquals(1L, TargetLedger.resolve(null, ledgers))
        assertEquals(2L, TargetLedger.resolve(2, ledgers))
    }

    @Test
    fun `M6-1_16 deleted or investment target falls back to first cashbook by sort, none gives null`() {
        val mixed = listOf(LedgerRef(4, INVESTMENT, 0), LedgerRef(3, CASHBOOK, 1), LedgerRef(1, CASHBOOK, 2))
        assertEquals(3L, TargetLedger.resolve(9, mixed))
        assertEquals(3L, TargetLedger.resolve(4, mixed))
        assertEquals(1L, TargetLedger.resolve(1, mixed))

        val investOnly = listOf(LedgerRef(4, INVESTMENT, 0), LedgerRef(5, INVESTMENT, 1))
        assertNull(TargetLedger.resolve(4, investOnly))
        assertNull(TargetLedger.resolve(null, investOnly))
    }

    @Test
    fun `M6-1_16 equal sort orders fall back to the smaller id whatever the input order`() {
        val tied = listOf(LedgerRef(7, CASHBOOK, 0), LedgerRef(2, CASHBOOK, 0), LedgerRef(1, INVESTMENT, 0))
        assertEquals(2L, TargetLedger.resolve(null, tied))
        assertEquals(2L, TargetLedger.resolve(null, tied.reversed()))
        assertEquals(2L, TargetLedger.resolve(1, tied))
    }

    @Test
    fun `M6-1_17 resolve laws over generated registries`(): Unit = runBlocking {
        checkAll(Arb.long()) { seed ->
            val rnd = Random(seed)
            val n = rnd.nextInt(1, 9)
            val ids = (1L..20L).shuffled(rnd).take(n)
            val orders = (0..30).shuffled(rnd).take(n)
            val ledgers = ids.mapIndexed { i, id ->
                LedgerRef(id, if (rnd.nextBoolean()) CASHBOOK else INVESTMENT, orders[i])
            }
            val stored: Long? = when (rnd.nextInt(3)) {
                0 -> null
                1 -> ids[rnd.nextInt(n)]
                else -> (1L..30L).filter { it !in ids }.random(rnd)
            }
            val r = TargetLedger.resolve(stored, ledgers)
            val cash = ledgers.filter { it.type == CASHBOOK }
            val msg = "stored=$stored ledgers=$ledgers"
            assertEquals(msg, r == null, cash.isEmpty())
            if (r != null) assertEquals(msg, CASHBOOK, ledgers.single { it.id == r }.type)
            val expected = when {
                cash.any { it.id == stored } -> stored
                cash.isEmpty() -> null
                else -> cash.minBy { it.sortOrder }.id
            }
            assertEquals(msg, expected, r)
            assertEquals(msg, r, TargetLedger.resolve(stored, ledgers.shuffled(rnd)))
        }
    }
}
