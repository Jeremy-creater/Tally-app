package app.tally.core.backup

import app.tally.core.notify.EntrySource
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 备份格式第 4 版：账目和待确认的账多了来源。第 4 版每一行都必须写明；旧版本读出来一律没有来源。 */
class BackupV4Test {
    private val s = BackupSamples.goldenV4
    private val lists = listOf("entries", "pendingPayments")

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun golden() = parse(BackupSamples.goldenV4Text())

    private fun decode(o: JsonObject) = BackupCodec.decode(o.toString())

    private fun ok(text: String) = (BackupCodec.decode(text) as BackupDecodeResult.Ok).snapshot

    private fun JsonObject.mapRow(list: String, index: Int, change: (JsonObject) -> JsonObject): JsonObject {
        val rows = getValue(list).jsonArray.mapIndexed { i, row -> if (i == index) change(row.jsonObject) else row }
        return JsonObject(this + (list to JsonArray(rows)))
    }

    private fun sources(o: JsonObject, list: String): List<JsonElement?> = o.getValue(list).jsonArray.map { it.jsonObject["source"] }

    // M41-10
    @Test
    fun `sources survive encode and decode row by row`(): Unit = runBlocking {
        val seenEntries = mutableSetOf<EntrySource?>()
        val seenPending = mutableSetOf<EntrySource?>()
        checkAll(PropTestConfig(iterations = 1000), BackupSamples.validSnapshots) { snap ->
            val decoded = ok(BackupCodec.encode(snap))
            assertEquals(snap.entries.map { it.source }, decoded.entries.map { it.source })
            assertEquals(snap.pendingPayments.map { it.source }, decoded.pendingPayments.map { it.source })
            assertEquals(snap, decoded)
            seenEntries += snap.entries.map { it.source }
            seenPending += snap.pendingPayments.map { it.source }
        }
        val all = setOf(null, EntrySource.WECHAT, EntrySource.ALIPAY)
        assertEquals(all, seenEntries)
        assertEquals(all, seenPending)
    }

    // M41-11
    @Test
    fun `golden v4 sample decodes exactly and is valid`() {
        assertEquals(BackupDecodeResult.Ok(s), BackupCodec.decode(BackupSamples.goldenV4Text()))
        assertEquals(BackupValidation.Ok, BackupValidator.validate(s))
    }

    // M41-11
    @Test
    fun `a v4 snapshot writes the source key on every row, null included`() {
        // 规格变化（M5-2）：分类加了图标，当前格式是第 5 版。
        assertEquals(5, BackupSnapshot.FORMAT_VERSION)
        val o = parse(BackupCodec.encode(s))
        assertEquals(JsonPrimitive(4), o["formatVersion"])
        val expected = listOf(JsonPrimitive("WECHAT"), JsonPrimitive("ALIPAY"), JsonNull)
        for (list in lists) assertEquals(list, expected, sources(o, list))
    }

    private val olderSamples get() = listOf(BackupSamples.goldenText(), BackupSamples.goldenV2Text(), BackupSamples.goldenV3Text())

    // M41-12
    @Test
    fun `unedited older samples decode with no source anywhere`() {
        for (text in olderSamples) {
            val snap = ok(text)
            assertTrue(snap.entries.isNotEmpty())
            assertEquals(snap.entries.map { null }, snap.entries.map { it.source })
            assertEquals(snap.pendingPayments.map { null }, snap.pendingPayments.map { it.source })
        }
    }

    // M41-13
    @Test
    fun `a stray source key in an older file is ignored whatever it holds`() {
        for (text in olderSamples) {
            val clean = ok(text)
            for (stray in listOf(JsonPrimitive("WECHAT"), JsonPrimitive("bogus"), JsonPrimitive(7))) {
                var o = parse(text)
                for (list in lists) {
                    val rows = o[list]?.jsonArray ?: continue
                    o = JsonObject(o + (list to JsonArray(rows.map { JsonObject(it.jsonObject + ("source" to stray)) })))
                }
                assertEquals("$stray", BackupDecodeResult.Ok(clean), decode(o))
            }
        }
    }

    // M41-14
    @Test
    fun `a v4 row without the source key is Corrupt, wherever it sits`(): Unit = runBlocking {
        for (list in lists) {
            val broken = golden().mapRow(list, 1) { JsonObject(it - "source") }
            assertEquals(list, BackupDecodeResult.Corrupt, decode(broken))
        }
        checkAll(PropTestConfig(iterations = 50), Arb.int(0..2)) { index ->
            for (list in lists) {
                assertEquals("$list[$index]", BackupDecodeResult.Corrupt, decode(golden().mapRow(list, index) { JsonObject(it - "source") }))
            }
        }
    }

    // M41-15
    @Test
    fun `an unknown source value is Corrupt and version 6 is newer`() {
        val bad = listOf(JsonPrimitive("BANK"), JsonPrimitive("wechat"), JsonPrimitive(""), JsonPrimitive(1))
        for (list in lists) {
            for (value in bad) {
                val broken = golden().mapRow(list, 1) { JsonObject(it + ("source" to value)) }
                assertEquals("$list $value", BackupDecodeResult.Corrupt, decode(broken))
            }
        }
        assertEquals(BackupDecodeResult.NewerVersion(6), decode(JsonObject(golden() + ("formatVersion" to JsonPrimitive(6)))))
    }
}
