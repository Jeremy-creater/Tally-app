package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.golden
import app.tally.core.backup.AppBackupSamples.goldenFromOld
import app.tally.core.backup.AppBackupSamples.goldenInvest
import app.tally.core.backup.AppBackupSamples.goldenV6Text
import app.tally.core.backup.AppBackupSamples.goldenV7Text
import app.tally.core.backup.AppBackupSamples.goldenText
import app.tally.core.invest.TradeType
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F12-12：第 9 版备份存 priceE8；第 6～8 版的 priceE6 读入时乘 100，且只乘一次。全部假数据。 */
class Price8BackupTest {
    private val maxPrice = 10_000_000_000_000_000L
    private val config = PropTestConfig(iterations = 200)

    private fun full(text: String, password: String? = null): AppBackup {
        val r = AppBackupCodec.decode(text, password)
        assertTrue("$r".take(200), r is AppBackupDecodeResult.Full)
        return (r as AppBackupDecodeResult.Full).backup
    }

    private fun AppBackup.invest() = ledgers.mapNotNull { it.invest }
    private fun AppBackup.tradePrices() = invest().flatMap { i -> i.trades.map { it.priceE8 } }
    private fun AppBackup.rowPrices() = invest().flatMap { i -> i.prices.map { it.priceE8 } }

    private fun parse(text: String) = Json.parseToJsonElement(text) as JsonObject

    /** 改每本投资账本的 invest 对象。 */
    private fun JsonObject.editInvest(change: (JsonObject) -> JsonObject): JsonObject {
        val ledgers = (this["ledgers"] as JsonArray).map { l ->
            val lo = l as JsonObject
            val invest = lo["invest"] as? JsonObject
            if (invest == null) lo else JsonObject(lo + ("invest" to change(invest)))
        }
        return JsonObject(this + ("ledgers" to JsonArray(ledgers)))
    }

    /** 改 [list] 里第 [index] 行。 */
    private fun JsonObject.editRow(list: String, index: Int, change: (Map<String, JsonElement>) -> Map<String, JsonElement>) =
        editInvest { i ->
            val rows = (i[list] as JsonArray).mapIndexed { n, r -> if (n == index) JsonObject(change(r as JsonObject)) else r }
            JsonObject(i + (list to JsonArray(rows)))
        }

    private fun JsonObject.version(v: Int) = JsonObject(this + ("formatVersion" to JsonPrimitive(v)))

    private val expectedTrades = listOf(402_500_000L, 0L, 408_600_000L)

    // B1
    @Test
    fun `B1 every old sample reads with prices times 100`() {
        for (text in listOf(goldenText(), goldenV7Text(), goldenV6Text())) {
            val b = full(text)
            assertEquals(expectedTrades, b.tradePrices())
            assertEquals(listOf(408_600_000L), b.rowPrices())
            assertEquals(10, b.formatVersion)
            assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(b))
        }
        assertEquals(goldenFromOld.invest().single().exchanges, full(goldenV6Text()).invest().single().exchanges)
        val opening = javaClass.getResource("/backup/app-v6-opening-sample.json")!!.readText(Charsets.UTF_8)
        val b = full(opening)
        assertEquals(listOf(1_000_000_000L, 1_200_000_000L, 3_333_300L), b.tradePrices())
        assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(b))
    }

    // B2
    @Test
    fun `B2 every invest ledger is converted`() {
        val root = parse(goldenText())
        val ledgers = root["ledgers"] as JsonArray
        val invest = ledgers[1] as JsonObject
        val second = JsonObject(invest + ("id" to JsonPrimitive(4)) + ("name" to JsonPrimitive("港股")))
        val b = full(JsonObject(root + ("ledgers" to JsonArray(ledgers + second))).toString())
        assertEquals(2, b.invest().size)
        assertEquals(expectedTrades + expectedTrades, b.tradePrices())
        assertEquals(listOf(408_600_000L, 408_600_000L), b.rowPrices())
    }

    private fun withPrices(trade: Long, price: Long): AppBackup {
        val invest = goldenInvest.copy(
            trades = goldenInvest.trades.map { if (it.type == TradeType.DIVIDEND) it else it.copy(priceE8 = trade) },
            prices = goldenInvest.prices.map { it.copy(priceE8 = price) },
        )
        return golden.copy(formatVersion = 9, ledgers = golden.ledgers.map { if (it.invest == null) it else it.copy(invest = invest) })
    }

    // B3
    @Test
    fun `B3 a version 9 backup round trips with any price`(): Unit = runBlocking {
        checkAll(config, Arb.long(1L..maxPrice), Arb.long(1L..maxPrice)) { t, p ->
            val b = withPrices(t, p)
            assertEquals(b, full(AppBackupCodec.encode(b)))
        }
        val b = withPrices(1_234_567, 1)
        assertEquals(b, full(AppBackupCodec.encodeEncrypted(b, "secret1", 1000), "secret1"))
    }

    // B4
    @Test
    fun `B4 old prices are converted once, not again on the next save`(): Unit = runBlocking {
        checkAll(config, Arb.list(Arb.long(1L..100_000_000_000_000L), 1..5)) { old ->
            val root = parse(goldenText()).editInvest { i ->
                val rows = old.mapIndexed { n, p ->
                    JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(n + 1), "securityId" to JsonPrimitive(1),
                            "priceE6" to JsonPrimitive(p), "enteredAt" to JsonPrimitive(n),
                        ),
                    )
                }
                JsonObject(i + ("prices" to JsonArray(rows)))
            }
            val first = full(root.toString())
            assertEquals(old.map { it * 100 }, first.rowPrices())
            assertEquals(first, full(AppBackupCodec.encode(first)))
        }
    }

    // B5
    @Test
    fun `B5 an encrypted version 8 file is converted`() {
        val b = full(BackupCrypto.encrypt(goldenText(), "secret1", 1000), "secret1")
        assertEquals(expectedTrades, b.tradePrices())
        assertEquals(listOf(408_600_000L), b.rowPrices())
    }

    private fun outOfRange(list: String, index: Int, value: Long): Pair<AppBackup, AppBackupValidation> {
        val b = full(parse(goldenText()).editRow(list, index) { it + ("priceE6" to JsonPrimitive(value)) }.toString())
        return b to AppBackupValidator.validate(b)
    }

    private fun assertOutOfRange(table: InvestTable, v: AppBackupValidation) =
        assertEquals(AppBackupValidation.Invalid(AppBackupIssue.OutOfRange(3, table, 1)), v)

    // B6
    @Test
    fun `B6 an old price too large to rescale is reported out of range`() {
        for (huge in listOf(92_233_720_368_547_759L, Long.MAX_VALUE)) {
            val (trade, v1) = outOfRange("trades", 0, huge)
            assertEquals(Long.MAX_VALUE, trade.tradePrices().first())
            assertOutOfRange(InvestTable.TRADE, v1)
            val (price, v2) = outOfRange("prices", 0, huge)
            assertEquals(Long.MAX_VALUE, price.rowPrices().first())
            assertOutOfRange(InvestTable.PRICE, v2)
        }
    }

    // B6b
    @Test
    fun `B6b a product that would wrap back into range is still out of range`() {
        val wraps = 184_467_440_737_095_517L
        val (price, v) = outOfRange("prices", 0, wraps)
        assertEquals(listOf(Long.MAX_VALUE), price.rowPrices())
        assertOutOfRange(InvestTable.PRICE, v)
        val root = parse(goldenText()).editRow("trades", 0) { it + ("priceE6" to JsonPrimitive(wraps)) + ("type" to JsonPrimitive("OPENING")) }
        val opening = full(root.toString())
        assertEquals(Long.MAX_VALUE, opening.tradePrices().first())
        assertOutOfRange(InvestTable.TRADE, AppBackupValidator.validate(opening))
    }

    // B7
    @Test
    fun `B7 an old file needs an integer priceE6 and ignores a stray priceE8`() {
        val bad = listOf(null, JsonPrimitive("100"), JsonPrimitive(1.5), JsonNull)
        for (list in listOf("trades", "prices")) {
            for (value in bad) {
                for (stray in listOf(false, true)) {
                    val root = parse(goldenText()).editRow(list, 0) { row ->
                        var r = if (value == null) row - "priceE6" else row + ("priceE6" to value)
                        if (stray) r = r + ("priceE8" to JsonPrimitive(7))
                        r
                    }
                    assertEquals("$list $value $stray", AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(root.toString()))
                }
            }
        }
        val b = full(parse(goldenText()).editRow("prices", 0) { it + ("priceE8" to JsonPrimitive(7)) }.toString())
        assertEquals(listOf(408_600_000L), b.rowPrices())
    }

    // B8
    @Test
    fun `B8 version 9 needs priceE8 and version 11 is newer`() {
        assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(parse(goldenText()).version(9).toString()))
        assertEquals(AppBackupDecodeResult.NewerVersion(11), AppBackupCodec.decode(parse(goldenText()).version(11).toString()))
    }

    // B9
    @Test
    fun `B9 the version 9 sample file reads as this backup and writes back the same`() {
        val text = javaClass.getResource("/backup/app-v9-sample.json")!!.readText(Charsets.UTF_8)
        val invest = goldenInvest.copy(
            trades = goldenInvest.trades.zip(expectedTrades) { t, p -> t.copy(priceE8 = p) },
            prices = listOf(BackupPrice(1, 1, 408_600_000, 1_796_000_000_000), BackupPrice(2, 2, 1_234_567, 1_796_000_000_001)),
        )
        val expected = golden.copy(formatVersion = 9, ledgers = golden.ledgers.map { if (it.invest == null) it else it.copy(invest = invest) })
        assertEquals(expected, full(text))
        assertEquals(parse(text), parse(AppBackupCodec.encode(expected)))
    }

    private fun validate(trade: Long, price: Long): AppBackupValidation {
        val invest = goldenInvest.copy(
            trades = listOf(BackupTrade(1, 1, TradeType.BUY, 0, 1, trade, 0, 100, "")),
            prices = listOf(BackupPrice(1, 1, price, 0)),
            exchanges = emptyList(), cash = emptyList(),
        )
        return AppBackupValidator.validate(golden.copy(ledgers = golden.ledgers.map { if (it.invest == null) it else it.copy(invest = invest) }))
    }

    // A1
    @Test
    fun `A1 prices up to 100 million are valid and above are out of range`() {
        assertEquals(AppBackupValidation.Ok, validate(maxPrice, maxPrice))
        assertOutOfRange(InvestTable.TRADE, validate(maxPrice + 1, 1))
        assertOutOfRange(InvestTable.PRICE, validate(maxPrice, maxPrice + 1))
        assertOutOfRange(InvestTable.PRICE, validate(maxPrice, 0))
    }

    // A2
    @Test
    fun `A2 a price row is valid exactly inside the range`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { p ->
            assertEquals(p in 1..maxPrice, validate(maxPrice, p) == AppBackupValidation.Ok)
        }
    }
}
