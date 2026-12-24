package app.tally.core.budget

import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 预算剩余 = 预算 − 已用；超支时是负数。 */
class BudgetRemainingTest {
    @Test
    fun `remaining is what is left, negative once over`() {
        assertEquals(42_500L, BudgetStatus(100_000, 57_500).remainingCents)
        assertEquals(0L, BudgetStatus(100, 100).remainingCents)
        assertEquals(-14_049L, BudgetStatus(500_000, 514_049).remainingCents)
    }

    @Test
    fun `used plus remaining is always the budget`(): Unit = runBlocking {
        checkAll(Arb.long(1L..1_000_000_000L), Arb.long(0L..2_000_000_000L)) { budget, used ->
            val s = BudgetStatus(budget, used)
            assertEquals(budget, s.usedCents + s.remainingCents)
            assertEquals(s.state == BudgetState.Over, s.remainingCents < 0)
        }
    }
}
