package app.tally.core.backup

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** 备份格式第 5 版：分类多了图标。第 5 版每个分类都必须写明；旧版本里的同名内容不认。 */
class BackupV5Test {
    private val s = BackupSamples.goldenV4.copy(
        formatVersion = 5,
        categories = BackupSamples.goldenV4.categories.mapIndexed { i, c -> c.copy(icon = listOf("🚀", "🅿️", "☕", "🛍️", "🍜")[i % 5]) },
    )

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun encoded() = parse(BackupCodec.encode(s))

    private fun decode(o: JsonObject) = BackupCodec.decode(o.toString())

    private fun JsonObject.mapRow(list: String, index: Int, change: (JsonObject) -> JsonObject): JsonObject {
        val rows = getValue(list).jsonArray.mapIndexed { i, row -> if (i == index) change(row.jsonObject) else row }
        return JsonObject(this + (list to JsonArray(rows)))
    }

    // M2-24
    @Test
    fun `a new backup is version 5 and icons survive encode and decode`(): Unit = runBlocking {
        assertEquals(5, BackupSnapshot.FORMAT_VERSION)
        val pieces = listOf("🚀", "🅿️", "🛍️", "☕", "👨‍👩‍👧", "a", "\"", "\\")
        checkAll(PropTestConfig(iterations = 300), BackupSamples.validSnapshots, Arb.long()) { snap, seed ->
            val r = Random(seed)
            val withIcons = snap.copy(categories = snap.categories.map { it.copy(icon = pieces.random(r)) })
            val text = BackupCodec.encode(withIcons)
            assertEquals(JsonPrimitive(5), parse(text)["formatVersion"])
            assertEquals(
                withIcons.categories.map { JsonPrimitive(it.icon) },
                parse(text).getValue("categories").jsonArray.map { it.jsonObject["icon"] },
            )
            assertEquals(BackupDecodeResult.Ok(withIcons), BackupCodec.decode(text))
        }
        assertEquals(BackupDecodeResult.Ok(s), decode(encoded()))
    }

    // M2-26
    @Test
    fun `a v5 category without a text icon is Corrupt`() {
        for (index in s.categories.indices) {
            assertEquals("$index", BackupDecodeResult.Corrupt, decode(encoded().mapRow("categories", index) { JsonObject(it - "icon") }))
        }
        for (bad in listOf(JsonNull, JsonPrimitive(5))) {
            val broken = encoded().mapRow("categories", 1) { JsonObject(it + ("icon" to bad)) }
            assertEquals("$bad", BackupDecodeResult.Corrupt, decode(broken))
        }
        assertEquals(BackupDecodeResult.Corrupt, decode(JsonObject(encoded() - "categories")))
    }

    // M2-27
    @Test
    fun `v5 still requires everything the earlier versions added`() {
        assertEquals(JsonPrimitive(5), encoded()["formatVersion"])
        for (list in listOf("entries", "pendingPayments")) {
            assertEquals(list, BackupDecodeResult.Corrupt, decode(encoded().mapRow(list, 1) { JsonObject(it - "source") }))
        }
        for (key in listOf("categoryBudgets", "recurringRules", "merchantRules", "pendingPayments")) {
            assertEquals(key, BackupDecodeResult.Corrupt, decode(JsonObject(encoded() - key)))
        }
    }

    // M2-28
    @Test
    fun `version 6 is newer`() {
        assertEquals(BackupDecodeResult.NewerVersion(6), decode(JsonObject(encoded() + ("formatVersion" to JsonPrimitive(6)))))
    }

    // M2-29（解码部分）
    @Test
    fun `an icon key planted in an older file is ignored whatever it holds`() {
        val samples = listOf(BackupSamples.goldenText(), BackupSamples.goldenV2Text(), BackupSamples.goldenV3Text(), BackupSamples.goldenV4Text())
        for (text in samples) {
            val clean = (BackupCodec.decode(text) as BackupDecodeResult.Ok).snapshot
            assertEquals(clean.categories.map { "" }, clean.categories.map { it.icon })
            for (stray in listOf(JsonPrimitive("🚀"), JsonPrimitive(7), JsonNull)) {
                var o = parse(text)
                for (i in 0 until o.getValue("categories").jsonArray.size) {
                    o = o.mapRow("categories", i) { JsonObject(it + ("icon" to stray)) }
                }
                assertEquals("v${clean.formatVersion} $stray", BackupDecodeResult.Ok(clean), decode(o))
            }
        }
    }

    // M2-31 / M2-32
    @Test
    fun `an icon longer than 16 chars is invalid, anything shorter passes`() {
        fun check(icon: String) =
            BackupValidator.validate(s.copy(categories = s.categories.mapIndexed { i, c -> if (i == 1) c.copy(icon = icon) else c }))
        val id = s.categories[1].id
        assertEquals(BackupValidation.Ok, check("x".repeat(16)))
        assertEquals(BackupValidation.Ok, check("🚀".repeat(8)))
        assertEquals(BackupValidation.Ok, check(""))
        assertEquals(BackupValidation.Invalid(BackupIssue.IconTooLong(id)), check("x".repeat(17)))
        assertEquals(BackupValidation.Invalid(BackupIssue.IconTooLong(id)), check("🚀".repeat(8) + "a"))
        assertEquals(BackupValidation.Invalid(BackupIssue.IconTooLong(id)), check(" ".repeat(17)))
    }
}
