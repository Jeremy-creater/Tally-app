package app.tally.core.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** 旧版本的备份里分类的某一行不是对象：整份当损坏。 */
class BackupCategoryRowTest {
    private fun check(text: String, version: Int) {
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(JsonPrimitive(version), root["formatVersion"])
        val rows = root.getValue("categories").jsonArray
        for (index in rows.indices) {
            val broken = rows.mapIndexed { i, row -> if (i == index) JsonPrimitive(7) else row }
            val file = JsonObject(root + ("categories" to JsonArray(broken)))
            assertEquals("v$version row $index", BackupDecodeResult.Corrupt, BackupCodec.decode(file.toString()))
        }
    }

    @Test
    fun `a v1 file with a category row that is a number is Corrupt`() = check(BackupSamples.goldenText(), 1)

    @Test
    fun `a v4 file with a category row that is a number is Corrupt`() = check(BackupSamples.goldenV4Text(), 4)
}
