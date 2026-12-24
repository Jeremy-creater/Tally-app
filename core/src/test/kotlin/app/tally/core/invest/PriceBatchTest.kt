package app.tally.core.invest

import app.tally.core.invest.InvestInputError.NotPositive
import app.tally.core.invest.InvestInputError.OverCap
import app.tally.core.invest.InvestInputError.TooManyDecimals
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PriceBatchTest {

    private fun row(id: Long, last: Long?, text: String) = PriceBatchRow(id, last, text)

    @Test
    fun `M8-2_1 change in basis points`() {
        val result = PriceBatch.evaluate(
            listOf(
                row(1, 402_500_000, "4.086"),
                row(2, 176_300_000, "1.742"),
                row(3, 250_000_000, "2.5"),
                row(4, null, "3"),
            ),
        )
        assertEquals(
            listOf(
                PriceToSave(1, 408_600_000),
                PriceToSave(2, 174_200_000),
                PriceToSave(3, 250_000_000),
                PriceToSave(4, 300_000_000),
            ),
            result.toSave,
        )
        assertEquals(mapOf(1L to 152L, 2L to -119L, 3L to 0L), result.changeBp)
        assertEquals(emptyMap<Long, InvestInputError>(), result.errors)
        assertEquals(4, result.filled)
        assertEquals(true, result.canSave)
    }

    @Test
    fun `M8-2_2 all blank saves nothing`() {
        val result = PriceBatch.evaluate(
            listOf(row(1, 402_500_000, ""), row(2, null, "   "), row(3, 100_000_000, "\t"), row(4, null, "　")),
        )
        assertEquals(emptyList<PriceToSave>(), result.toSave)
        assertEquals(emptyMap<Long, Long>(), result.changeBp)
        assertEquals(emptyMap<Long, InvestInputError>(), result.errors)
        assertEquals(0, result.filled)
        assertEquals(false, result.canSave)
    }

    @Test
    fun `M8-2_2 all filled saves all in input order`() {
        val result = PriceBatch.evaluate(listOf(row(9, null, "1"), row(2, null, "2"), row(5, null, "3")))
        assertEquals(
            listOf(PriceToSave(9, 100_000_000), PriceToSave(2, 200_000_000), PriceToSave(5, 300_000_000)),
            result.toSave,
        )
        assertEquals(3, result.filled)
        assertEquals(true, result.canSave)
    }

    @Test
    fun `M8-2_3 one bad item blocks the whole batch and names the bad ones`() {
        val result = PriceBatch.evaluate(
            listOf(row(1, 100_000_000, "1.5"), row(2, 100_000_000, "0"), row(3, null, "1.234567891")),
        )
        assertEquals(mapOf(2L to NotPositive, 3L to TooManyDecimals), result.errors)
        assertEquals(emptyList<PriceToSave>(), result.toSave)
        assertEquals(false, result.canSave)
        assertEquals(3, result.filled)
    }

    @Test
    fun `M8-2_4 half is rounded away from zero`() {
        val result = PriceBatch.evaluate(
            listOf(
                row(1, 200_000_000, "2.0001"),
                row(2, 200_000_000, "1.9999"),
                row(3, 200_000_000, "2.000099"),
            ),
        )
        assertEquals(mapOf(1L to 1L, 2L to -1L, 3L to 0L), result.changeBp)
        assertEquals(
            listOf(PriceToSave(1, 200_010_000), PriceToSave(2, 199_990_000), PriceToSave(3, 200_009_900)),
            result.toSave,
        )
    }

    @Test
    fun `M8-2_5 largest change fits and over cap is rejected`() {
        val largest = PriceBatch.evaluate(listOf(row(1, 100, "100000000")))
        assertEquals(listOf(PriceToSave(1, 10_000_000_000_000_000)), largest.toSave)
        assertEquals(mapOf(1L to 999_999_999_999_990_000L), largest.changeBp)
        assertEquals(true, largest.canSave)

        val over = PriceBatch.evaluate(listOf(row(1, 1, "100000000.00000001")))
        assertEquals(mapOf(1L to OverCap), over.errors)
        assertEquals(emptyList<PriceToSave>(), over.toSave)
        assertEquals(false, over.canSave)
    }

    /** 一项随机输入：[price] 非空表示合法价格；[error] 非空表示非法；都为空表示留空。 */
    private data class Item(val text: String, val price: Long?, val error: InvestInputError?, val last: Long?)

    private val items: Arb<Item> = arbitrary {
        val near = Arb.long(1L..300_000_000L).bind()
        val wide = Arb.long(1L..PriceParser.MAX_E8).bind()
        val price = if (Arb.int(0..1).bind() == 0) near else wide
        val last = when (Arb.int(0..4).bind()) {
            0 -> null
            1 -> price
            2 -> maxOf(1L, price + Arb.long(-50_000L..50_000L).bind())
            3 -> near
            else -> wide
        }
        when (Arb.int(0..9).bind()) {
            0 -> Item("", null, null, last)
            1 -> Item("  ", null, null, last)
            2 -> Item("0", null, NotPositive, last)
            3 -> Item("1.234567891", null, TooManyDecimals, last)
            4 -> Item("100000000.00000001", null, OverCap, last)
            else -> Item(PriceParser.formatPlain(price), price, null, last)
        }
    }

    @Test
    fun `M8-2_6 saved ids, change sign and canSave hold for any batch`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 2000), Arb.list(items, 0..6)) { batch ->
            // id 从大到小，保证“按输入顺序”和“按 id 排序”能区分开。
            val ids = batch.indices.map { (batch.size - it).toLong() }
            val result = PriceBatch.evaluate(batch.mapIndexed { i, it -> row(ids[i], it.last, it.text) })

            val expectedErrors = batch.indices.mapNotNull { i -> batch[i].error?.let { ids[i] to it } }.toMap()
            val nonBlank = batch.indices.filter { batch[it].price != null || batch[it].error != null }
            assertEquals(expectedErrors, result.errors)
            assertEquals(nonBlank.size, result.filled)
            assertEquals(nonBlank.isNotEmpty() && expectedErrors.isEmpty(), result.canSave)
            val expectedSave =
                if (expectedErrors.isEmpty()) nonBlank.map { PriceToSave(ids[it], batch[it].price!!) } else emptyList()
            assertEquals(expectedSave, result.toSave)

            val withChange = batch.indices.filter { batch[it].price != null && batch[it].last != null }
            assertEquals(withChange.map { ids[it] }.toSet(), result.changeBp.keys)
            for (i in withChange) {
                val price = batch[i].price!!
                val last = batch[i].last!!
                // |差价| × 10000 不到半个 last 时舍入为 0。
                val roundsToZero = BigInteger.valueOf(price - last).abs() * BigInteger.valueOf(20_000) <
                    BigInteger.valueOf(last)
                val sign = if (roundsToZero) 0 else java.lang.Long.signum(price - last)
                assertEquals("last=$last price=$price", sign, java.lang.Long.signum(result.changeBp.getValue(ids[i])))
            }
        }
    }
}
