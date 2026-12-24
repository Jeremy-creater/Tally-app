package app.tally.core.backup

import io.kotest.property.PropTestConfig
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 备份文件的读写：写出再读回一模一样；旧格式（v1 样例）永远能读；坏文件、别的文件、新版本文件都给出有类型的结果，不抛异常。 */
class BackupCodecTest {
    private fun golden(): JsonObject = Json.parseToJsonElement(BackupSamples.goldenText()).jsonObject

    private fun JsonObject.with(key: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(this + (key to value))

    private fun JsonObject.without(key: String) = JsonObject(this - key)

    // W9-01
    @Test
    fun `decode of encode returns the same snapshot`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.snapshots()) { s ->
            assertEquals(BackupDecodeResult.Ok(s), BackupCodec.decode(BackupCodec.encode(s)))
        }
    }

    // W9-01 (edges listed in the matrix, fixed so they always run)
    @Test
    fun `round trip keeps extreme ids, null parent, awkward notes and empty collections`() {
        val awkward = "a\u0000b\u0001\n\r\t  😀\"\\"
        val s = BackupSamples.golden.copy(
            categories = listOf(BackupCategory(Long.MAX_VALUE, null, app.tally.core.entry.EntryType.EXPENSE, awkward, Int.MIN_VALUE, true)),
            tags = emptyList(),
            entries = listOf(BackupSamples.golden.entries[0].copy(id = Long.MAX_VALUE, categoryId = Long.MAX_VALUE, note = awkward, cnyCents = 1_000_000_000)),
            entryTags = emptyList(),
            settings = emptyMap(),
        )
        assertEquals(BackupDecodeResult.Ok(s), BackupCodec.decode(BackupCodec.encode(s)))
        val empty = s.copy(categories = emptyList(), entries = emptyList())
        assertEquals(BackupDecodeResult.Ok(empty), BackupCodec.decode(BackupCodec.encode(empty)))
    }

    @Test
    fun `encoded text starts with the magic and version 1`() {
        val obj = Json.parseToJsonElement(BackupCodec.encode(BackupSamples.golden)).jsonObject
        assertEquals(JsonPrimitive("tally-backup"), obj["magic"])
        assertEquals(JsonPrimitive(1), obj["formatVersion"])
        assertEquals(1, obj.getValue("entryTags").jsonArray.size)
    }

    // W9-02
    @Test
    fun `golden v1 sample decodes to the expected snapshot`() {
        assertEquals(BackupDecodeResult.Ok(BackupSamples.golden), BackupCodec.decode(BackupSamples.goldenText()))
    }

    // W9-03
    @Test
    fun `garbage, empty and truncated text are Corrupt`() {
        val text = BackupSamples.goldenText()
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode("hello"))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode(""))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode(text.substring(0, text.length / 2)))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode("[]"))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode("null"))
    }

    // W9-03
    @Test
    fun `other magic is NotTallyBackup`() {
        assertEquals(BackupDecodeResult.NotTallyBackup, BackupCodec.decode(golden().with("magic", JsonPrimitive("other")).toString()))
        assertEquals(BackupDecodeResult.NotTallyBackup, BackupCodec.decode(golden().without("magic").toString()))
        assertEquals(BackupDecodeResult.NotTallyBackup, BackupCodec.decode("""{"a":1}"""))
    }

    // W9-03
    @Test
    fun `newer and older format versions are rejected by number`() {
        assertEquals(BackupDecodeResult.NewerVersion(6), BackupCodec.decode(golden().with("formatVersion", JsonPrimitive(6)).toString()))
        assertEquals(BackupDecodeResult.UnsupportedVersion(0), BackupCodec.decode(golden().with("formatVersion", JsonPrimitive(0)).toString()))
        // A newer file is not half-read: its body may be anything.
        val newerOddBody = """{"magic":"tally-backup","formatVersion":6,"ledger":{"rows":[]}}"""
        assertEquals(BackupDecodeResult.NewerVersion(6), BackupCodec.decode(newerOddBody))
    }

    // W9-03
    @Test
    fun `missing entries or a bad field value is Corrupt`() {
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode(golden().without("entries").toString()))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode(golden().without("formatVersion").toString()))
        val entries = golden().getValue("entries").jsonArray
        val badType = JsonArray(listOf(JsonObject(entries[0].jsonObject + ("type" to JsonPrimitive("BOGUS")))) + entries.drop(1))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode(golden().with("entries", badType).toString()))
        val badCents = JsonArray(listOf(JsonObject(entries[0].jsonObject + ("cnyCents" to JsonPrimitive("lots")))) + entries.drop(1))
        assertEquals(BackupDecodeResult.Corrupt, BackupCodec.decode(golden().with("entries", badCents).toString()))
    }

    // W9-03 (lead-accepted: unknown extra fields in a v1 file are ignored)
    @Test
    fun `unknown extra fields in v1 are accepted`() {
        val extra = golden().with("comment", JsonPrimitive("written by a later 0.x build"))
        assertEquals(BackupDecodeResult.Ok(BackupSamples.golden), BackupCodec.decode(extra.toString()))
    }

    @Test
    fun `decode never throws on arbitrary text`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 500), BackupSamples.text) { t ->
            val r = BackupCodec.decode(t)
            assertTrue("$r", r !is BackupDecodeResult.Ok)
        }
    }
}
