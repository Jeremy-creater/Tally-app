package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency
import app.tally.core.ledger.LedgerType
import app.tally.data.invest.PortfolioResult
import app.tally.data.meta.LedgerCreateResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M7-9.10：两本投资账本（真文件）的组合互不可见，收支账本里也没有；重启后还是这样。假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestIsolationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    private fun createdId(result: LedgerCreateResult): Long {
        assertTrue("expected Created, got $result", result is LedgerCreateResult.Created)
        return (result as LedgerCreateResult.Created).id
    }

    private suspend fun names(hub: LedgerHub, id: Long): List<String>? =
        hub.withLedger(id) { c -> c.invest.portfolios().first().map { it.name } }

    private fun rawCounts(a: Long, b: Long): List<Int> = listOf(
        files.count(LedgerHub.fileName(a), "invest_portfolio"),
        files.count(LedgerHub.fileName(b), "invest_portfolio"),
        files.count(LedgerFiles.TALLY, "invest_portfolio"),
    )

    @Test
    fun `M7-9_10 two real file ledgers are isolated, also after a restart`() = runBlocking {
        val c = files.start()
        val a = createdId(c.hub.create(LedgerType.INVESTMENT, "投资A"))
        val b = createdId(c.hub.create(LedgerType.INVESTMENT, "投资B"))
        val created = c.hub.withLedger(a) { it.invest.createPortfolio("组合A", InvestCurrency.CNY) }
        assertTrue("$created", created is PortfolioResult.Ok)

        assertEquals(emptyList<String>(), names(c.hub, b))
        assertEquals(listOf("组合A"), names(c.hub, a))
        assertEquals(emptyList<String>(), names(c.hub, 1))
        files.stop(c)
        assertEquals(listOf(1, 0, 0), rawCounts(a, b))

        val again = files.start()
        assertEquals(emptyList<String>(), names(again.hub, b))
        assertEquals(listOf("组合A"), names(again.hub, a))
        assertEquals(emptyList<String>(), names(again.hub, 1))
        files.stop(again)
        assertEquals(listOf(1, 0, 0), rawCounts(a, b))
    }
}
