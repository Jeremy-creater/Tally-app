package app.tally.ledger

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerNameResult
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.LedgerCreateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 账本中心同时被多处调用（M6-6.13、6.14）：删除只成功一次、读的人不崩；同时新建拿到不同的 id。假数据、真文件。 */
@RunWith(AndroidJUnit4::class)
class LedgerHubConcurrencyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val files = LedgerFiles(app)

    @Before
    fun clean() = files.cleanUp()

    @After
    fun tearDown() = files.cleanUp()

    @Test
    fun `M6-6_13 concurrent deletes and readers - exactly one delete wins and nobody crashes`() = runBlocking {
        repeat(10) { round ->
            files.cleanUp()
            val c = files.start()
            val hub = c.hub
            val created = hub.create(LedgerType.CASHBOOK, "旅行")
            assertEquals(LedgerCreateResult.Created(2), created)

            val deletes = (1..8).map { async(Dispatchers.Default) { hub.delete(2) } }
            val readers = (1..8).map { async(Dispatchers.Default) { hub.withLedger(2) { it.db.entryDao().count() } } }
            val results = deletes.awaitAll()
            val counts = readers.awaitAll()

            assertEquals("round $round: $results", 1, results.count { it is LedgerDeleteResult.Deleted })
            assertEquals("round $round: $results", 7, results.count { it == LedgerDeleteResult.NotFound })
            assertTrue("round $round: $counts", counts.all { it == null || it == 0 })
            assertEquals(listOf(1L), hub.ledgers().map { it.id })
            assertEquals(1L, hub.current.value.id)
            files.stop(c)
            assertFalse(files.exists("ledger_2.db"))
            assertEquals(listOf(1L), files.ledgerIds())
            assertEquals(setOf(1L), files.fileIds())
        }
    }

    @Test
    fun `M6-6_14 concurrent creates get distinct ids and contiguous order`() = runBlocking {
        val c = files.start()
        val hub = c.hub
        val results = (0 until 10).map { i -> async(Dispatchers.Default) { hub.create(LedgerType.CASHBOOK, "账本$i") } }.awaitAll()
        assertTrue("$results", results.all { it is LedgerCreateResult.Created })
        val ids = results.map { (it as LedgerCreateResult.Created).id }
        assertEquals(10, ids.toSet().size)
        assertEquals((2L..11L).toSet(), ids.toSet())
        assertEquals((0 until 10).map { "账本$it" }.toSet() + "生活账本", hub.ledgers().map { it.name }.toSet())

        val same = (1..2).map { async(Dispatchers.Default) { hub.create(LedgerType.INVESTMENT, "同名") } }.awaitAll()
        assertEquals(1, same.count { it is LedgerCreateResult.Created })
        assertEquals(1, same.count { it == LedgerCreateResult.Rejected(LedgerNameResult.Duplicate) })
        files.stop(c)

        assertEquals((0..11).toList(), files.sortOrders())
        assertEquals(12, files.ledgerIds().size)
        assertEquals(files.ledgerIds().toSet(), files.fileIds())
    }
}
