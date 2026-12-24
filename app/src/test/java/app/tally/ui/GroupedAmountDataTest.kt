package app.tally.ui

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.money.AmountParser
import app.tally.core.money.Currency
import app.tally.data.BudgetRepository
import app.tally.data.Budgets
import app.tally.data.CategoryRepository
import app.tally.data.EntryRepository
import app.tally.data.ExportRepository
import app.tally.data.SettingsRepository
import app.tally.data.TagRepository
import app.tally.data.category
import app.tally.data.cnyEntry
import app.tally.data.inMemoryDb
import app.tally.ui.budget.BudgetViewModel
import app.tally.ui.record.RecordViewModel
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.next
import io.kotest.property.RandomSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** F3-14：千分位只用于显示。导出的文件、输入框的预填和存下来的数都不能带分隔符，也不能变。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GroupedAmountDataTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val db = inMemoryDb()
    private val zone = UiFixture.zone

    @Before
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun close() {
        db.close()
        Dispatchers.resetMain()
    }

    private val max = AmountParser.MAX_CENTS

    /** 固定种子：边界值加上随机值。 */
    private fun amounts(count: Int, seed: Long): List<Long> {
        val random = RandomSource.seeded(seed)
        val arb = Arb.long(1L..max)
        return listOf(100_000L, 123_456L, max) + List(count) { arb.next(random) }
    }

    // M1-12
    @Test
    fun `the exported file has no thousands separators`(): Unit = runBlocking {
        val cat = db.category("三餐").id
        db.entryDao().insert(cnyEntry(cat, 123_456_789))
        db.entryDao().insert(
            cnyEntry(cat, 1_068_510).copy(currency = Currency.USD, originalCents = 150_000, rateMicros = 7_123_400),
        )
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val file = tmp.newFile("big.csv")
        assertEquals(2, ExportRepository(db, resolver, zone).export(Uri.fromFile(file), null))
        val text = file.readText()
        assertTrue(text, text.contains(",1234567.89,"))
        assertTrue(text, text.contains(",10685.10,"))
        assertTrue(text, text.contains(",1500.00,"))
        for (bad in listOf("1,234", "10,685", "1,500")) assertFalse("$bad in $text", text.contains(bad))
    }

    // M1-15
    @Test
    fun `saving prefilled budgets unchanged stores the same cents`(): Unit = runBlocking {
        val budgets = BudgetRepository(db)
        val vm = BudgetViewModel(budgets, CategoryRepository(db))
        val dining = db.category("餐饮").id
        val totals = amounts(10, seed = 1)
        val parts = amounts(10, seed = 2).reversed()
        for ((session, pair) in totals.zip(parts).withIndex()) {
            val stored = Budgets(pair.first, mapOf(dining to pair.second))
            budgets.save(stored.total, stored.categories)
            vm.open(session)
            val state = withTimeout(5_000) { vm.state.first { it.session == session && it.loaded } }
            assertEquals(emptyList<String>(), state.fields.map { it.text }.filter { ',' in it })
            // 打开后把库里改成别的数，保存必须把它改回打开时看到的数
            budgets.save(1, mapOf(dining to 1L))
            vm.save()
            assertEquals("fields: ${vm.state.value.fields}", emptyList<String>(), vm.state.value.fields.mapNotNull { it.error })
            withTimeout(5_000) { while (budgets.get() != stored) delay(10) }
            assertEquals(stored, budgets.get())
        }
    }

    // M1-16
    @Test
    fun `saving an existing record unchanged keeps its cents for any amount`(): Unit = runBlocking {
        val entries = EntryRepository(db, clock = { UiFixture.now })
        val vm = RecordViewModel(entries, TagRepository(db), SettingsRepository(db), db, { UiFixture.now }, zone)
        val cat = db.category("三餐").id
        for ((session, cents) in amounts(25, seed = 3).withIndex()) {
            val id = db.entryDao().insert(cnyEntry(cat, cents))
            vm.open(session, id)
            val state = withTimeout(5_000) { vm.state.first { it.session == session && it.loaded } }
            assertFalse("prefill ${state.amountText}", ',' in state.amountText)
            assertTrue("cannot save prefill ${state.amountText}", state.canSave)
            vm.save()
            withTimeout(5_000) { vm.state.first { it.session == session && it.finished } }
            val after = db.entryDao().getById(id)!!
            assertEquals(cents, after.cnyCents)
            assertEquals(cents, after.originalCents)
        }
    }
}
