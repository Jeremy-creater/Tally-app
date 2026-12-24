package app.tally.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.entry.EntryType.INCOME
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.core.money.RateTable
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** 汇率设置和“上次用的分类”（支出、收入各记各的）。 */
@OptIn(ExperimentalKotest::class)
@RunWith(AndroidJUnit4::class)
class SettingsRepositoryTest {
    private val db = inMemoryDb()
    private val settings = SettingsRepository(db)

    @After
    fun close() = db.close()

    private fun entry(type: EntryType, categoryId: Long) =
        ValidEntry(type, 100, Currency.CNY, 100, 1_000_000, categoryId, 1_796_097_600_000, "", emptySet())

    // W4-20 (example)
    @Test
    fun `last-used category is kept per type`(): Unit = runBlocking {
        val entries = EntryRepository(db)
        assertEquals(mapOf(EXPENSE to null, INCOME to null), settings.lastUsedCategories())
        entries.add(entry(EXPENSE, db.category("三餐").id))
        entries.add(entry(INCOME, db.category("工资").id))
        entries.add(entry(EXPENSE, db.category("打车").id))
        assertEquals(db.category("打车").id, settings.lastUsedCategory(EXPENSE))
        assertEquals(db.category("工资").id, settings.lastUsedCategory(INCOME))
        assertEquals(
            mapOf(EXPENSE to db.category("打车").id, INCOME to db.category("工资").id),
            settings.lastUsedCategories(),
        )
    }

    // W4-20
    @Test
    fun `last-used per type is the category of the latest new entry of that type`(): Unit = runBlocking {
        val names = listOf("三餐", "打车", "房贷", "游戏", "工资", "副业", "年终奖")
        checkAll(PropTestConfig(iterations = 20), Arb.list(Arb.element(names), 1..15)) { saves ->
            val fresh = inMemoryDb()
            try {
                val cats = names.associateWith { fresh.category(it) }
                val entries = EntryRepository(fresh)
                saves.forEach { n -> entries.add(entry(cats.getValue(n).type, cats.getValue(n).id)) }
                val repo = SettingsRepository(fresh)
                for (type in EntryType.entries) {
                    val expected = saves.lastOrNull { cats.getValue(it).type == type }?.let { cats.getValue(it).id }
                    assertEquals("$type after $saves", expected, repo.lastUsedCategory(type))
                }
            } finally {
                fresh.close()
            }
        }
    }

    @Test
    fun `rates round-trip, stablecoins follow USD until set, and can be cleared`(): Unit = runBlocking {
        assertEquals(RateTable(usd = null, usdt = null, usdc = null), settings.rateTable())
        settings.setRate(Currency.USD, 7_123_400)
        assertEquals(RateTable(usd = 7_123_400, usdt = null, usdc = null), settings.rateTable())
        settings.setRate(Currency.USDT, 7_200_000)
        settings.setRate(Currency.USDC, 1_000_000_000)
        assertEquals(RateTable(usd = 7_123_400, usdt = 7_200_000, usdc = 1_000_000_000), settings.rateTable())
        settings.setRate(Currency.USDT, null)
        assertEquals(RateTable(usd = 7_123_400, usdt = null, usdc = 1_000_000_000), settings.rateTable())
    }

    @Test
    fun `settings use the documented keys`(): Unit = runBlocking {
        settings.setRate(Currency.USD, 7_000_000)
        settings.setRate(Currency.USDT, 7_100_000)
        settings.setRate(Currency.USDC, 7_200_000)
        settings.setLastUsedCategory(EXPENSE, 12)
        settings.setLastUsedCategory(INCOME, 56)
        val dao = db.settingDao()
        assertEquals("7000000", dao.get("rate.USD"))
        assertEquals("7100000", dao.get("rate.USDT"))
        assertEquals("7200000", dao.get("rate.USDC"))
        assertEquals("12", dao.get("lastCategory.EXPENSE"))
        assertEquals("56", dao.get("lastCategory.INCOME"))
    }

    @Test
    fun `invalid rates are refused and unreadable stored values count as unset`(): Unit = runBlocking {
        for ((cur, v) in listOf(Currency.CNY to 7_000_000L, Currency.USD to 0L, Currency.USD to 1_000_000_001L)) {
            try {
                settings.setRate(cur, v)
                throw AssertionError("setRate($cur, $v) accepted")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
        assertEquals(RateTable(usd = null), settings.rateTable())
        db.settingDao().put("rate.USD", "abc")
        db.settingDao().put("lastCategory.EXPENSE", "x")
        assertEquals(RateTable(usd = null), settings.rateTable())
        assertNull(settings.lastUsedCategory(EXPENSE))
    }
}
