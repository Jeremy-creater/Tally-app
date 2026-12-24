package app.tally.core.backup

import app.tally.core.backup.AppBackupSamples.golden
import app.tally.core.invest.CashKind
import io.kotest.property.PropTestConfig
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 整机备份第 7 版（和能升上来的第 6 版）的编解码（矩阵 4.1～4.7）。 */
class AppBackupCodecTest {
    private fun goldenTree(): JsonObject = Json.parseToJsonElement(AppBackupSamples.goldenText()) as JsonObject

    private fun decode(o: JsonElement) = AppBackupCodec.decode(o.toString())

    private fun full(b: AppBackup) = AppBackupDecodeResult.Full(b)

    /** 树里每个位置的路径（对象的键是 String，数组下标是 Int）。 */
    private fun paths(e: JsonElement, prefix: List<Any> = emptyList()): List<List<Any>> = when (e) {
        is JsonObject -> e.entries.flatMap { (k, v) -> listOf(prefix + k) + paths(v, prefix + k) }
        is JsonArray -> e.flatMapIndexed { i, v -> listOf(prefix + i) + paths(v, prefix + i) }
        else -> emptyList()
    }

    /** [replace] 返回 null 表示删掉这个位置。 */
    private fun edit(e: JsonElement, path: List<Any>, replace: (JsonElement) -> JsonElement?): JsonElement {
        val head = path.first()
        val rest = path.drop(1)
        fun next(child: JsonElement) = if (rest.isEmpty()) replace(child) else edit(child, rest, replace)
        return if (e is JsonObject) {
            val key = head as String
            val changed = next(e.getValue(key))
            JsonObject(if (changed == null) e - key else e + (key to changed))
        } else {
            val list = (e as JsonArray).toMutableList()
            val i = head as Int
            val changed = next(list[i])
            if (changed == null) list.removeAt(i) else list[i] = changed
            JsonArray(list)
        }
    }

    // 4.1
    @Test
    fun `the hand written v6 sample reads as exactly this backup`() {
        assertEquals(full(golden), AppBackupCodec.decode(AppBackupSamples.goldenText()))
        assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(golden))
    }

    // 4.2
    @Test
    fun `versions 1 to 5 are read by the old codec and returned as legacy`() {
        val v5 = BackupCodec.encode(AppBackupSamples.goldenCashbook)
        val samples = listOf(
            BackupSamples.goldenText(), BackupSamples.goldenV2Text(), BackupSamples.goldenV3Text(), BackupSamples.goldenV4Text(), v5,
        )
        for ((i, text) in samples.withIndex()) {
            val old = BackupCodec.decode(text) as BackupDecodeResult.Ok
            assertEquals(i + 1, old.snapshot.formatVersion)
            assertEquals(AppBackupDecodeResult.Legacy(old.snapshot), AppBackupCodec.decode(text))
        }
        // The old codec's refusals come through as well.
        val broken = JsonObject((Json.parseToJsonElement(v5) as JsonObject) - "recurringRules")
        assertEquals(AppBackupDecodeResult.Corrupt, decode(broken))
    }

    // 4.3
    @Test
    fun `any valid backup survives encode then decode and passes validation`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 300), AppBackupSamples.validBackups) { backup ->
            assertEquals(full(backup), AppBackupCodec.decode(AppBackupCodec.encode(backup)))
            assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(backup))
        }
    }

    // 4.4
    @Test
    fun `a missing key anywhere makes the file unreadable and never becomes an empty list`() {
        val tree = goldenTree()
        assertEquals(full(golden), decode(tree))
        // Entries of a settings map are data, not format keys; the settings key itself is included.
        val keys = paths(tree).filter { it.last() is String && !(it.size >= 2 && it[it.size - 2] == "settings") }
        assertTrue("only ${keys.size} keys", keys.size > 200)
        for (path in keys) {
            val broken = edit(tree, path) { null }
            val expected = if (path == listOf<Any>("magic")) AppBackupDecodeResult.NotTallyBackup else AppBackupDecodeResult.Corrupt
            assertEquals(path.joinToString("."), expected, decode(broken))
        }
    }

    // 4.5
    @Test
    fun `no input makes decode throw and no truncated file is read`() {
        val text = AppBackupCodec.encode(golden)
        assertEquals(full(golden), AppBackupCodec.decode(text))
        for (end in 0 until text.length) {
            assertFalse("prefix $end", AppBackupCodec.decode(text.substring(0, end)) is AppBackupDecodeResult.Full)
        }
        val tree = goldenTree()
        val swaps = listOf(
            JsonNull, JsonPrimitive("x"), JsonPrimitive("1"), JsonPrimitive(-1), JsonPrimitive(true), JsonPrimitive(1.5),
            JsonPrimitive(Long.MAX_VALUE), Json.parseToJsonElement("123456789012345678901234567890"), Json.parseToJsonElement("1e999"),
            JsonArray(emptyList()), JsonObject(emptyMap()), JsonArray(listOf(JsonNull)),
        )
        for (path in paths(tree)) {
            for (swap in swaps) assertNotNull(decode(edit(tree, path) { swap }))
        }
        val rnd = Random(4)
        repeat(3_000) {
            val bytes = text.toByteArray()
            repeat(rnd.nextInt(1, 8)) { bytes[rnd.nextInt(bytes.size)] = rnd.nextInt(256).toByte() }
            assertNotNull(AppBackupCodec.decode(bytes.toString(Charsets.UTF_8)))
            assertNotNull(AppBackupCodec.decode(rnd.nextBytes(rnd.nextInt(0, 200)).toString(Charsets.UTF_8)))
        }
        // Nesting deep enough to exhaust the stack is still just a bad file.
        val head = """{"magic":"tally-backup","formatVersion":6,"x":"""
        for (open in listOf("[", "{\"a\":")) {
            assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(head + open.repeat(500_000)))
            assertEquals(AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(open.repeat(500_000)))
        }
    }

    @Test
    fun `a version 6 file reads with the amount received turned from cents into 1e-8 units`() {
        val v6 = AppBackupCodec.decode(AppBackupSamples.goldenV6Text())
        assertEquals(full(AppBackupSamples.goldenFromOld), v6)
        val exchanges = ((v6 as AppBackupDecodeResult.Full).backup.ledgers[1].invest!!).exchanges
        assertEquals(listOf(138_947_000_000L, 780_000_000_000L, 361_250_000_000L), exchanges.map { it.toE8 })
        // written out again it is a version 10 file, and reads back the same
        assertEquals(v6, AppBackupCodec.decode(AppBackupCodec.encode(v6.backup)))
    }

    @Test
    fun `a version 7 file reads with no cash records and every exchange from outside to outside`() {
        val v7 = AppBackupCodec.decode(AppBackupSamples.goldenV7Text()) as AppBackupDecodeResult.Full
        assertEquals(full(AppBackupSamples.goldenFromOld), v7)
        val invest = v7.backup.ledgers[1].invest!!
        assertEquals(emptyList<BackupCash>(), invest.cash)
        assertTrue(invest.exchanges.all { it.fromExternal && it.toExternal })
        assertEquals(10, v7.backup.formatVersion)
        assertEquals(AppBackupValidation.Ok, AppBackupValidator.validate(v7.backup))
    }

    @Test
    fun `the version 8 sample keeps its own sources, destinations and cash records`() {
        val v8 = (AppBackupCodec.decode(AppBackupSamples.goldenText()) as AppBackupDecodeResult.Full).backup
        val invest = v8.ledgers[1].invest!!
        assertEquals(listOf(true to false, false to false, true to true), invest.exchanges.map { it.fromExternal to it.toExternal })
        assertEquals(listOf(CashKind.IN, CashKind.OUT, CashKind.OPENING), invest.cash.map { it.kind })
        assertEquals(listOf(10_000_000_000_000L, 1_234_567_800L, 5_000_000L), invest.cash.map { it.amountE8 })
    }

    @Test
    fun `a version 6 amount too big to turn into 1e-8 units is kept out of range, not wrapped`() {
        val text = AppBackupSamples.goldenV6Text().replace("\"toMinor\": 138947", "\"toMinor\": 9223372036854775")
        val decoded = (AppBackupCodec.decode(text) as AppBackupDecodeResult.Full).backup
        assertEquals(Long.MAX_VALUE, decoded.ledgers[1].invest!!.exchanges.first { it.id == 1L }.toE8)
        assertTrue(AppBackupValidator.validate(decoded) != AppBackupValidation.Ok)
    }

    // 4.6
    @Test
    fun `the header decides which reader is used`() {
        val tree = goldenTree()
        fun version(v: JsonElement, body: Map<String, JsonElement> = tree) = decode(JsonObject(body + ("formatVersion" to v)))
        assertEquals(AppBackupDecodeResult.NewerVersion(11), version(JsonPrimitive(11)))
        assertEquals(AppBackupDecodeResult.NewerVersion(11), version(JsonPrimitive(11), mapOf("magic" to JsonPrimitive("tally-backup"))))
        assertEquals(AppBackupDecodeResult.UnsupportedVersion(0), version(JsonPrimitive(0)))
        assertEquals(AppBackupDecodeResult.UnsupportedVersion(-1), version(JsonPrimitive(-1)))
        assertEquals(AppBackupDecodeResult.Corrupt, version(JsonPrimitive("6")))
        assertEquals(AppBackupDecodeResult.Corrupt, version(JsonNull))
        assertEquals(AppBackupDecodeResult.Corrupt, version(JsonPrimitive(99_999_999_999L)))
        for (magic in listOf(JsonPrimitive("other"), JsonPrimitive(6), JsonNull, JsonArray(emptyList()))) {
            assertEquals("$magic", AppBackupDecodeResult.NotTallyBackup, decode(JsonObject(tree + ("magic" to magic))))
        }
        for (text in listOf("", "[]", "6", "\"tally-backup\"", "{", "not json")) {
            assertEquals(text, AppBackupDecodeResult.Corrupt, AppBackupCodec.decode(text))
        }
    }

    // 4.7
    @Test
    fun `an embedded cashbook must be a complete version 5 Tally backup`() {
        val tree = goldenTree()
        val header = listOf<Any>("ledgers", 0, "cashbook")
        for (v in listOf(1, 4, 6, 0)) {
            val broken = edit(tree, header + "formatVersion") { JsonPrimitive(v) }
            assertEquals("$v", AppBackupDecodeResult.Corrupt, decode(broken))
        }
        assertEquals(AppBackupDecodeResult.Corrupt, decode(edit(tree, header + "magic") { JsonPrimitive("other") }))
    }
}
