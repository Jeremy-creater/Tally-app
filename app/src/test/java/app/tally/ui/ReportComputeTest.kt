package app.tally.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.stats.Period
import app.tally.data.StatsRepository
import app.tally.data.inMemoryDb
import app.tally.ui.report.OnLaterChange
import app.tally.ui.report.ReportViewModel
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.LinkedBlockingQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 交给它的活先扣着，测试决定什么时候、按什么顺序做。 */
private class HeldDispatcher : CoroutineDispatcher() {
    val held = LinkedBlockingQueue<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        held.add(block)
    }
}

/** 等 [done] 成立；期间让主线程把排着的事做完。 */
private fun await(what: String, done: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (done()) return
        assertTrue("等不到：$what", System.nanoTime() < deadline)
        Thread.sleep(5)
    }
}

/** 报表的计算不占界面线程；慢的旧结果盖不掉新的。F-DEC 假数据。 */
@RunWith(AndroidJUnit4::class)
class ReportComputeTest {
    private val db = inMemoryDb()
    private val compute = HeldDispatcher()
    private val stats = StatsRepository(db, compute)
    private val clock = { UiFixture.now }

    @After
    fun close() {
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun viewModel() =
        ReportViewModel(stats, db, clock, UiFixture.zone, MonthSelection(clock, UiFixture.zone))

    /** 放行扣着的活，直到 [done]。 */
    private fun release(what: String, done: () -> Boolean) = await(what) {
        compute.held.poll()?.run()
        done() && compute.held.isEmpty()
    }

    @Test
    fun `the repository computes the report on the given dispatcher`() {
        runBlocking { UiFixture.seedFDec(db) }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val result = scope.async {
            stats.report(Period.Month(YearMonth.of(2026, 12)), EntryType.EXPENSE, LocalDate.parse("2026-12-08"), UiFixture.zone)
        }
        await("计算交给指定的线程") { compute.held.isNotEmpty() || result.isCompleted }
        assertFalse("没经过指定的线程就算完了", result.isCompleted)
        release("算完") { result.isCompleted }
        assertEquals(514_049L, runBlocking { result.await() }.totalCents)
        scope.cancel()
    }

    @Test
    fun `the page shows nothing until the computation has run`() {
        runBlocking { UiFixture.seedFDec(db) }
        val vm = viewModel()
        vm.refresh()
        await("计算交给指定的线程") { compute.held.isNotEmpty() || vm.state.value.report != null }
        assertNull("没经过指定的线程就出数了", vm.state.value.report)
        release("出数") { vm.state.value.report != null }
        assertEquals(514_049L, vm.state.value.report?.totalCents)
        vm.viewModelScope.cancel()
    }

    @Test
    fun `an older slower result never overwrites the newer selection`() {
        runBlocking { UiFixture.seedFDec(db) }
        val vm = viewModel()
        vm.refresh()
        await("支出的计算排上") { compute.held.isNotEmpty() }
        val slow = compute.held.take()

        vm.setType(EntryType.INCOME)
        release("收入出数") { vm.state.value.report != null }
        assertEquals(1_230_001L, vm.state.value.report?.totalCents)

        slow.run()
        release("旧的做完") { true }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(EntryType.INCOME, vm.state.value.report?.type)
        assertEquals(1_230_001L, vm.state.value.report?.totalCents)
        assertEquals(setOf(EntryType.INCOME), vm.state.value.rows.values.map { it.type }.toSet())
        vm.viewModelScope.cancel()
    }
}

/** 进页面时本来就会读一次；后台“有变化”的信号只在之后真的变了才再读。 */
@RunWith(AndroidJUnit4::class)
class OnLaterChangeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `nothing runs on entry and once per later change`() {
        val changes = MutableStateFlow(3)
        var runs = 0
        rule.setContent { OnLaterChange(changes) { runs++ } }
        rule.waitForIdle()
        assertEquals(0, runs)
        changes.value = 4
        rule.waitForIdle()
        assertEquals(1, runs)
        changes.value = 5
        rule.waitForIdle()
        assertEquals(2, runs)
    }
}
