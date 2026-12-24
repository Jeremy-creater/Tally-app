package app.tally.core.category

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 周期账用着的分类不能删；原因和“还有记录”分开说。 */
class CategoryDeleteRecurringTest {
    // M24-01 (rule side)
    @Test
    fun `a category used by recurring rules cannot be deleted`() {
        val used = DeleteCheck.Refused(RefuseReason.UsedByRecurring)
        assertEquals(used, CategoryRules.canDelete(0, recurringRules = 1))
        assertEquals(used, CategoryRules.canDelete(0, listOf(0, 0), recurringRules = 3))
        assertEquals(DeleteCheck.Allowed, CategoryRules.canDelete(0, listOf(0, 0), recurringRules = 0))
    }

    // 有账又有周期账时报“还有记录”：就算删掉周期账也还是删不了。
    @Test
    fun `deletion is allowed only with no entries and no rules, entries are reported first`(): Unit = runBlocking {
        checkAll(Arb.int(0..3), Arb.list(Arb.int(0..3), 0..4), Arb.int(0..3)) { own, children, rules ->
            val expected = when {
                own > 0 || children.any { it > 0 } -> DeleteCheck.Refused(RefuseReason.InUse)
                rules > 0 -> DeleteCheck.Refused(RefuseReason.UsedByRecurring)
                else -> DeleteCheck.Allowed
            }
            assertEquals(expected, CategoryRules.canDelete(own, children, rules))
        }
    }
}
