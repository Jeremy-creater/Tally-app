package app.tally.data.invest

import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.PriceParser
import app.tally.core.invest.PriceToSave
import app.tally.data.TallyDatabase
import app.tally.data.inMemoryDb
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 投资仓库：批量存现价（整批一起存或一条都不存）。内存库，全部假数据。 */
@RunWith(AndroidJUnit4::class)
class InvestPriceBatchRepositoryTest {
    private var now = at("2026-12-11 10:00")
    private var clockCalls = 0
    private val db: TallyDatabase = inMemoryDb()

    /** 每问一次时间就往后走 1 毫秒：整批只能取一次时间，才会记成同一时刻。 */
    private val repo = InvestRepository(db, { clockCalls++; now++ }, Dispatchers.Default)

    @After
    fun close() = db.close()

    private suspend fun securities(count: Int): List<Long> {
        val p = okId(repo.createPortfolio("组合A", CNY))
        return (1..count).map { okId(repo.createSecurity(p, "标的$it")) }
    }

    private fun priceRows(): List<String> = db.rawRows("SELECT securityId, priceE8, enteredAt FROM invest_price ORDER BY id")

    // 6.1
    @Test
    fun `a batch stores one row per item, all with the same time`() = runBlocking {
        val (a, b) = securities(2)
        val start = now

        assertEquals(PriceBatchWrite.Ok(2), repo.enterPrices(listOf(PriceToSave(a, 408_600_000), PriceToSave(b, 174_200_000))))

        assertEquals(listOf("$a|408600000|$start", "$b|174200000|$start"), priceRows())
    }

    @Test
    fun `a price equal to the last one is stored again, and the edges are accepted`() = runBlocking {
        val (a, b) = securities(2)
        rawPrice(db, a, 408_600_000, 1_000)
        val start = now

        val result = repo.enterPrices(listOf(PriceToSave(a, 408_600_000), PriceToSave(b, PriceParser.MAX_E8)))

        assertEquals(PriceBatchWrite.Ok(2), result)
        assertEquals(listOf("$a|408600000|1000", "$a|408600000|$start", "$b|${PriceParser.MAX_E8}|$start"), priceRows())
        assertEquals(PriceBatchWrite.Ok(1), repo.enterPrices(listOf(PriceToSave(b, 1))))
        assertEquals("$b|1|${start + 1}", priceRows().last())
    }

    @Test
    fun `an empty batch stores nothing`() = runBlocking {
        securities(1)

        assertEquals(PriceBatchWrite.Ok(0), repo.enterPrices(emptyList()))
        assertEquals(emptyList<String>(), priceRows())
    }

    // 6.2
    @Test
    fun `one bad item rejects the whole batch and writes nothing`() = runBlocking {
        val (a, b) = securities(2)
        rawPrice(db, a, 700_000_000)
        val good = PriceToSave(a, 408_600_000)
        val bad = listOf(
            PriceToSave(9_999, 100_000_000),
            PriceToSave(b, 0),
            PriceToSave(b, -1),
            PriceToSave(b, PriceParser.MAX_E8 + 1),
        )

        for (item in bad) {
            assertRefusedUnchanged(db, PriceBatchWrite.Rejected(item.securityId)) { repo.enterPrices(listOf(good, item)) }
            assertRefusedUnchanged(db, PriceBatchWrite.Rejected(item.securityId)) { repo.enterPrices(listOf(item, good)) }
        }
    }

    // 6.2 (property)
    @Test
    fun `any batch is stored completely or not at all`(): Unit = runBlocking {
        val ids = securities(4)
        // 0 = 好的，1 = 价格 0，2 = 超上限，3 = 标的不存在
        checkAll(PropTestConfig(seed = 20261214L, iterations = 40), Arb.list(Arb.int(0, 5), 0..4)) { kinds ->
            val batch = kinds.mapIndexed { i, k ->
                when (k) {
                    1 -> PriceToSave(ids[i], 0)
                    2 -> PriceToSave(ids[i], PriceParser.MAX_E8 + 1)
                    3 -> PriceToSave(9_000L + i, 500_000_000)
                    else -> PriceToSave(ids[i], (i + 1) * 100_000_000L)
                }
            }
            val firstBad = batch.indices.firstOrNull { kinds[it] in 1..3 }
            val before = priceRows()
            val time = now

            val result = repo.enterPrices(batch)

            if (firstBad == null) {
                assertEquals("$kinds", PriceBatchWrite.Ok(batch.size), result)
                assertEquals("$kinds", before + batch.map { "${it.securityId}|${it.priceE8}|$time" }, priceRows())
            } else {
                assertEquals("$kinds", PriceBatchWrite.Rejected(batch[firstBad].securityId), result)
                assertEquals("$kinds", before, priceRows())
            }
        }
    }

    // 6.3
    @Test
    fun `a failure while inserting the second price leaves no new row`() = runBlocking {
        val (a, b) = securities(2)
        rawPrice(db, a, 700_000_000, 1_000)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER boom BEFORE INSERT ON invest_price WHEN NEW.securityId = $b BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )

        try {
            val result = repo.enterPrices(listOf(PriceToSave(a, 408_600_000), PriceToSave(b, 174_200_000)))
            fail("expected the write to fail, got $result")
        } catch (e: SQLiteException) {
            // expected
        }

        assertEquals(listOf("$a|700000000|1000"), priceRows())
    }
}
