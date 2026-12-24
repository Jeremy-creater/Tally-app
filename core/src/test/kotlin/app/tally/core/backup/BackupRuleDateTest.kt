package app.tally.core.backup

import app.tally.core.backup.BackupIssue.InvalidRuleDate
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** 周期账的日期要在 1900～2200 年之间，否则拒绝恢复。 */
class BackupRuleDateTest {
    private val s = BackupSamples.goldenV2
    private val rule = s.recurringRules.single()

    private val min = LocalDate.of(1900, 1, 1).toEpochDay()
    private val max = LocalDate.of(2200, 12, 31).toEpochDay()

    private val fields: Map<String, (Long) -> BackupRecurringRule> = mapOf(
        "startDay" to { day -> rule.copy(startDay = day) },
        "handledThroughDay" to { day -> rule.copy(handledThroughDay = day) },
        "lastGeneratedDay" to { day -> rule.copy(lastGeneratedDay = day) },
    )

    private fun check(r: BackupRecurringRule) = BackupValidator.validate(s.copy(recurringRules = listOf(r)))

    @Test
    fun `any day field outside 1900 to 2200 is rejected`() {
        for ((name, with) in fields) {
            for (day in listOf(min - 1, max + 1, Long.MIN_VALUE, Long.MAX_VALUE)) {
                assertEquals("$name=$day", BackupValidation.Invalid(InvalidRuleDate(7)), check(with(day)))
            }
        }
    }

    @Test
    fun `the first and last day of the range and empty cursors are accepted`() {
        for ((name, with) in fields) {
            for (day in listOf(min, max)) assertEquals("$name=$day", BackupValidation.Ok, check(with(day)))
        }
        assertEquals(BackupValidation.Ok, check(rule.copy(handledThroughDay = null, lastGeneratedDay = null)))
    }
}
