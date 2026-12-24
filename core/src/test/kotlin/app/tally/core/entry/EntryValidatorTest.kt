package app.tally.core.entry

import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.entry.EntryType.INCOME
import app.tally.core.money.Currency
import app.tally.core.money.FxConverter
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateTable
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class EntryValidatorTest {
    private val cats = SeededCategories.build()
    private val t0 = 1_796_097_600_000
    private val noRates = RateTable(usd = null)

    private fun draft(type: EntryType, amount: Long, currency: Currency, category: String?) =
        EntryDraft(type, amount, currency, category?.let(cats::id), t0)

    private fun ok(r: EntryResult): ValidEntry = when (r) {
        is EntryResult.Ok -> r.entry
        is EntryResult.Err -> { fail("expected Ok, got $r"); error("unreachable") }
    }

    private fun err(e: EntryError) = EntryResult.Err(e)

    // W4-03
    @Test
    fun `CNY entry stores original = cny and rate 1_000_000`() {
        val e = ok(EntryValidator.validate(draft(EXPENSE, 1230, Currency.CNY, "三餐"), cats.list, noRates))
        assertEquals(
            ValidEntry(EXPENSE, 1230, Currency.CNY, 1230, 1_000_000, cats.id("三餐"), t0, "", emptySet()),
            e,
        )
    }

    // W4-04
    @Test
    fun `foreign entry is converted at the current rate`() {
        val usd = ok(EntryValidator.validate(draft(EXPENSE, 1050, Currency.USD, "三餐"), cats.list, RateTable(usd = 7_123_400)))
        assertEquals(7480L, usd.cnyCents)
        assertEquals(1050L, usd.originalCents)
        assertEquals(7_123_400L, usd.rateMicros)
        assertEquals(Currency.USD, usd.currency)

        val usdt = ok(
            EntryValidator.validate(draft(EXPENSE, 100, Currency.USDT, "三餐"), cats.list, RateTable(usd = 7_000_000, usdt = null)),
        )
        assertEquals(700L, usdt.cnyCents)
        assertEquals(100L, usdt.originalCents)
        assertEquals(7_000_000L, usdt.rateMicros)
        assertEquals(Currency.USDT, usdt.currency)
    }

    @Test
    fun `note, time, type and normalised tags are carried over`() {
        val d = EntryDraft(INCOME, 500, Currency.CNY, cats.id("工资"), 123L, "年底 发", listOf(" 旅行 ", "旅行", "  ", "日本　学习"))
        assertEquals(
            ValidEntry(INCOME, 500, Currency.CNY, 500, 1_000_000, cats.id("工资"), 123L, "年底 发", setOf("旅行", "日本 学习")),
            ok(EntryValidator.validate(d, cats.list, noRates)),
        )
    }

    // W4-05
    @Test
    fun `each guard gives its typed error`() {
        val usd = RateTable(usd = 7_000_000)
        fun v(d: EntryDraft, rates: RateTable = usd) = EntryValidator.validate(d, cats.list, rates)
        assertEquals(err(EntryError.NoCategory), v(draft(EXPENSE, 100, Currency.CNY, null)))
        assertEquals(err(EntryError.CategoryTypeMismatch), v(draft(INCOME, 100, Currency.CNY, "三餐")))
        assertEquals(err(EntryError.CategoryTypeMismatch), v(draft(EXPENSE, 100, Currency.CNY, "工资")))
        assertEquals(err(EntryError.UnknownCategory), v(EntryDraft(EXPENSE, 100, Currency.CNY, 999, t0)))
        assertEquals(err(EntryError.NonPositiveAmount), v(draft(EXPENSE, 0, Currency.CNY, "三餐")))
        assertEquals(err(EntryError.NonPositiveAmount), v(draft(EXPENSE, -1, Currency.CNY, "三餐")))
        assertEquals(err(EntryError.OverCap), v(draft(EXPENSE, 1_000_000_001, Currency.CNY, "三餐")))
        assertEquals(err(EntryError.MissingRate(Currency.USD)), v(draft(EXPENSE, 100, Currency.USD, "三餐"), noRates))
        assertEquals(
            err(EntryError.MissingRate(Currency.USDC)),
            v(draft(EXPENSE, 100, Currency.USDC, "三餐"), RateTable(usd = null, usdt = 7_000_000, usdc = null)),
        )
        // precedence: amount, then category, then rate
        assertEquals(err(EntryError.NonPositiveAmount), v(draft(EXPENSE, 0, Currency.CNY, null)))
        assertEquals(err(EntryError.NoCategory), v(draft(EXPENSE, 100, Currency.USD, null), noRates))
        // cap itself is allowed
        assertTrue(v(draft(EXPENSE, 1_000_000_000, Currency.CNY, "三餐")) is EntryResult.Ok)
    }

    // W4-05b
    @Test
    fun `a new entry cannot go into a hidden category`() {
        val hiddenParent = cats.hiding("娱乐")
        val hiddenChild = cats.hiding("游戏")
        fun v(c: SeededCategories, name: String) =
            EntryValidator.validate(draft(EXPENSE, 1000, Currency.CNY, name), c.list, noRates)
        assertEquals(err(EntryError.CategoryHidden), v(hiddenParent, "游戏"))
        assertEquals(err(EntryError.CategoryHidden), v(hiddenChild, "游戏"))
        assertEquals(err(EntryError.CategoryHidden), v(hiddenParent, "娱乐"))
        assertTrue(v(hiddenChild, "娱乐") is EntryResult.Ok)
    }

    private val rateArb = Arb.long(1L..1_000_000_000L)
    private val tableArb = Arb.bind(rateArb.orNull(), rateArb.orNull(), rateArb.orNull()) { u, t, c -> RateTable(u, t, c) }
    private fun categoryArb(type: EntryType) = Arb.element(cats.visible(type).map { it.id })

    // W4-06
    @Test
    fun `every accepted entry obeys the conversion law, and only a missing rate or a zero result rejects a sound draft`(): Unit = runBlocking {
        val draftArb = Arb.enum<EntryType>().flatMap { type ->
            Arb.bind(Arb.long(1L..1_000_000_000L), Arb.enum<Currency>(), categoryArb(type)) { amount, cur, cat ->
                EntryDraft(type, amount, cur, cat, t0)
            }
        }
        checkAll(draftArb, tableArb) { d, table ->
            val expectedRate = table.rate(d.currency)
            when (val r = EntryValidator.validate(d, cats.list, table)) {
                is EntryResult.Ok -> {
                    val e = r.entry
                    assertEquals(MoneyResult.Ok(e.rateMicros), expectedRate)
                    assertEquals(d.amountCents, e.originalCents)
                    assertEquals(FxConverter.toCnyCents(e.originalCents, e.rateMicros), e.cnyCents)
                    assertEquals(d.currency, e.currency)
                    assertEquals(d.categoryId, e.categoryId)
                }
                is EntryResult.Err -> if (expectedRate is MoneyResult.Ok) {
                    // PRD F2-5
                    assertEquals("unexpected $r for $d / $table", EntryError.RoundsToZero, r.error)
                    assertEquals(0L, FxConverter.toCnyCents(d.amountCents, expectedRate.value))
                } else {
                    assertTrue("unexpected $r for $d / $table", expectedRate is MoneyResult.Err)
                    assertEquals(EntryError.MissingRate(d.currency), r.error)
                }
            }
        }
    }

    private val storedUsd = ValidEntry(EXPENSE, 7000, Currency.USD, 1000, 7_000_000, cats.id("三餐"), t0, "", emptySet())
    private val table75 = RateTable(usd = 7_500_000)

    // W4-07
    @Test
    fun `editing the amount keeps the stored rate`() {
        val d = EntryDraft.from(storedUsd).copy(amountCents = 2000)
        val e = ok(EntryValidator.revalidateEdit(storedUsd, d, cats.list, table75))
        assertEquals(14000L, e.cnyCents)
        assertEquals(2000L, e.originalCents)
        assertEquals(7_000_000L, e.rateMicros)
    }

    // W4-07b
    @Test
    fun `an old entry in a hidden category can still be edited`() {
        val hidden = cats.hiding("娱乐")
        val e10 = ValidEntry(EXPENSE, 4000, Currency.CNY, 4000, 1_000_000, cats.id("游戏"), t0, "", emptySet())
        val e = ok(EntryValidator.revalidateEdit(e10, EntryDraft.from(e10).copy(amountCents = 5000), hidden.list, noRates))
        assertEquals(5000L, e.cnyCents)
        assertEquals(cats.id("游戏"), e.categoryId)
    }

    @Test
    fun `an edit cannot move an entry into a different hidden category`() {
        val hidden = cats.hiding("娱乐")
        val d = EntryDraft.from(storedUsd).copy(categoryId = cats.id("游戏"))
        assertEquals(err(EntryError.CategoryHidden), EntryValidator.revalidateEdit(storedUsd, d, hidden.list, table75))
    }

    @Test
    fun `edits still apply the amount and category guards`() {
        fun v(d: EntryDraft) = EntryValidator.revalidateEdit(storedUsd, d, cats.list, table75)
        val base = EntryDraft.from(storedUsd)
        assertEquals(err(EntryError.NonPositiveAmount), v(base.copy(amountCents = 0)))
        assertEquals(err(EntryError.OverCap), v(base.copy(amountCents = 1_000_000_001)))
        assertEquals(err(EntryError.NoCategory), v(base.copy(categoryId = null)))
        assertEquals(err(EntryError.UnknownCategory), v(base.copy(categoryId = 999)))
        assertEquals(err(EntryError.CategoryTypeMismatch), v(base.copy(type = INCOME)))
        assertEquals(err(EntryError.MissingRate(Currency.USDC)), EntryValidator.revalidateEdit(storedUsd, base.copy(currency = Currency.USDC), cats.list, noRates))
    }

    // W4-08
    @Test
    fun `changing the currency captures the current rate`() {
        val toUsdt = ok(EntryValidator.revalidateEdit(storedUsd, EntryDraft.from(storedUsd).copy(currency = Currency.USDT), cats.list, table75))
        assertEquals(7_500_000L, toUsdt.rateMicros)
        assertEquals(7500L, toUsdt.cnyCents)
        assertEquals(Currency.USDT, toUsdt.currency)

        val toCny = ok(EntryValidator.revalidateEdit(storedUsd, EntryDraft.from(storedUsd).copy(currency = Currency.CNY), cats.list, table75))
        assertEquals(1_000_000L, toCny.rateMicros)
        assertEquals(1000L, toCny.cnyCents)
        assertEquals(1000L, toCny.originalCents)
    }

    // W4-09
    @Test
    fun `same-currency edit needs no current rate`() {
        val e = ok(EntryValidator.revalidateEdit(storedUsd, EntryDraft.from(storedUsd).copy(note = "改"), cats.list, noRates))
        assertEquals(7_000_000L, e.rateMicros)
        assertEquals(7000L, e.cnyCents)
        assertEquals("改", e.note)
    }

    // W4-10
    @Test
    fun `edits that keep the currency never touch the stored rate`(): Unit = runBlocking {
        val storedArb = Arb.enum<EntryType>().flatMap { type ->
            Arb.bind(Arb.long(1L..1_000_000_000L), Arb.enum<Currency>(), rateArb, categoryArb(type)) { amount, cur, rate, cat ->
                val r = if (cur == Currency.CNY) 1_000_000L else rate
                ValidEntry(type, FxConverter.toCnyCents(amount, r), cur, amount, r, cat, t0, "", emptySet())
            }
        }
        val pairArb = storedArb.flatMap { s ->
            Arb.bind(Arb.long(1L..1_000_000_000L), categoryArb(s.type), Arb.long(0L..4_000_000_000_000L), Arb.string(0..10)) { amount, cat, at, note ->
                s to EntryDraft.from(s).copy(amountCents = amount, categoryId = cat, occurredAt = at, note = note)
            }
        }
        checkAll(pairArb, tableArb) { (stored, d), table ->
            // PRD F2-5
            if (FxConverter.toCnyCents(d.amountCents, stored.rateMicros) == 0L) {
                assertEquals(err(EntryError.RoundsToZero), EntryValidator.revalidateEdit(stored, d, cats.list, table))
                return@checkAll
            }
            val e = ok(EntryValidator.revalidateEdit(stored, d, cats.list, table))
            assertEquals(stored.rateMicros, e.rateMicros)
            assertEquals(FxConverter.toCnyCents(d.amountCents, stored.rateMicros), e.cnyCents)
            assertEquals(d.amountCents, e.originalCents)
            assertEquals(d.categoryId, e.categoryId)
            assertEquals(d.occurredAt, e.occurredAt)
            assertEquals(d.note, e.note)
        }
    }
}
