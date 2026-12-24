package app.tally.core.entry

import app.tally.core.backup.BackupCategory
import app.tally.core.backup.BackupEntry
import app.tally.core.backup.BackupSnapshot
import app.tally.core.backup.BackupValidation
import app.tally.core.backup.BackupValidator
import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.RateTable
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FX-1：外币折成人民币不足 1 分的账不能存（存了首页会除零、备份无法恢复）。 */
class ZeroCnyEntryTest {
    private val cats = SeededCategories.build()
    private val meal = cats.id("三餐")
    private val rejected: EntryResult = EntryResult.Err(EntryError.RoundsToZero)

    private fun usd(cents: Long) = EntryDraft(EXPENSE, cents, Currency.USD, meal, 0)

    @Test
    fun `US 1 cent at rate 0_4 is rejected`() {
        assertEquals(rejected, EntryValidator.validate(usd(1), cats.list, RateTable(usd = 400_000)))
    }

    @Test
    fun `half a cent rounds up to 1 and is accepted, just below is rejected`() {
        val ok = EntryValidator.validate(usd(1), cats.list, RateTable(usd = 500_000))
        assertEquals(1L, (ok as EntryResult.Ok).entry.cnyCents)
        assertEquals(rejected, EntryValidator.validate(usd(1), cats.list, RateTable(usd = 499_999)))
    }

    @Test
    fun `an edit that would round to zero is rejected`() {
        val stored = ValidEntry(EXPENSE, 400, Currency.USD, 1000, 400_000, meal, 0, "", emptySet())
        val draft = EntryDraft.from(stored).copy(amountCents = 1)
        assertEquals(rejected, EntryValidator.revalidateEdit(stored, draft, cats.list, RateTable(usd = null)))
    }

    private val amounts = Arb.choice(Arb.long(1L..200L), Arb.long(1L..1_000_000_000L))
    private val rates = Arb.choice(Arb.long(1L..2_000_000L), Arb.long(1L..1_000_000_000L))

    private fun snapshot(e: ValidEntry) = BackupSnapshot(
        createdAt = 0,
        categories = listOf(
            BackupCategory(cats.ref("三餐").parentId!!, null, EXPENSE, "餐饮", 0, false),
            BackupCategory(meal, cats.ref("三餐").parentId, EXPENSE, "三餐", 0, false),
        ),
        tags = emptyList(),
        entries = listOf(
            BackupEntry(1, e.type, e.cnyCents, e.currency, e.originalCents, e.rateMicros, e.categoryId, e.occurredAt, e.note, 0),
        ),
        entryTags = emptyList(),
        settings = emptyMap(),
    )

    @Test
    fun `every accepted entry is at least 1 cent and passes backup validation, the rest are exactly the zero ones`(): Unit =
        runBlocking {
            val drafts = Arb.bind(amounts, Arb.enum<Currency>()) { a, c -> EntryDraft(EXPENSE, a, c, meal, 0) }
            checkAll(drafts, rates) { d, rate ->
                val used = if (d.currency == Currency.CNY) 1_000_000L else rate
                val cny = FxConverter.toCnyCents(d.amountCents, used)
                when (val r = EntryValidator.validate(d, cats.list, RateTable(rate, rate, rate))) {
                    is EntryResult.Ok -> {
                        assertTrue("stored ${r.entry.cnyCents} cents for $d / $rate", r.entry.cnyCents > 0)
                        assertEquals(BackupValidation.Ok, BackupValidator.validate(snapshot(r.entry)))
                    }
                    is EntryResult.Err -> {
                        assertEquals(EntryError.RoundsToZero, r.error)
                        assertEquals(0L, cny)
                    }
                }
            }
        }
}
