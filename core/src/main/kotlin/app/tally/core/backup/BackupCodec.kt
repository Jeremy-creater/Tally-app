package app.tally.core.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 读备份文件的结果。除 [Ok] 外都表示没读出内容，原因各不相同。 */
sealed interface BackupDecodeResult {
    data class Ok(val snapshot: BackupSnapshot) : BackupDecodeResult

    /** 不是完整的 JSON，或者缺字段、字段值类型不对。 */
    data object Corrupt : BackupDecodeResult

    /** 是 JSON，但不是 Tally 的备份（没有或不是 "tally-backup" 标记）。 */
    data object NotTallyBackup : BackupDecodeResult

    /** 更新版本的 Tally 写的：这一版不认识，整份不读。 */
    data class NewerVersion(val version: Int) : BackupDecodeResult

    /** 版本号小于 1，不存在这样的格式。 */
    data class UnsupportedVersion(val version: Int) : BackupDecodeResult
}

/** 备份文件和 [BackupSnapshot] 互转（UTF-8 文本的 JSON）。读的时候从不抛异常。 */
object BackupCodec {
    private val ADDED_IN_V2 = setOf("categoryBudgets", "recurringRules")
    private val ADDED_IN_V3 = setOf("merchantRules", "pendingPayments")

    /** 第 4 版给这两个列表的每一行加了 [SOURCE_KEY]。 */
    private val SOURCED_LISTS = listOf("entries", "pendingPayments")
    private const val SOURCE_KEY = "source"

    /** 第 5 版给分类的每一行加了 [ICON_KEY]。 */
    private val ICONED_LISTS = listOf("categories")
    private const val ICON_KEY = "icon"

    private val json = Json {
        encodeDefaults = true
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun encode(snapshot: BackupSnapshot): String = json.encodeToString(BackupSnapshot.serializer(), snapshot)

    fun decode(text: String): BackupDecodeResult = try {
        decodeChecked(text)
    } catch (e: Exception) {
        BackupDecodeResult.Corrupt
    }

    private fun decodeChecked(text: String): BackupDecodeResult {
        val root = json.parseToJsonElement(text) as? JsonObject ?: return BackupDecodeResult.Corrupt
        val magic = root["magic"] as? JsonPrimitive
        if (magic == null || !magic.isString || magic.content != BackupSnapshot.MAGIC) return BackupDecodeResult.NotTallyBackup
        val version = (root["formatVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: return BackupDecodeResult.Corrupt
        return when {
            version > BackupSnapshot.FORMAT_VERSION -> BackupDecodeResult.NewerVersion(version)
            version < 1 -> BackupDecodeResult.UnsupportedVersion(version)
            // 旧版本没有后来加的项：同名的内容当作不认识的字段丢掉。
            version == 1 -> read(withoutIcons(withoutSources(JsonObject(root - ADDED_IN_V2 - ADDED_IN_V3))))
            // 这些项在类里有默认值（为了读旧版本）；该有的版本缺了不能当成空的，那样恢复会悄悄删数据。
            !root.keys.containsAll(ADDED_IN_V2) -> BackupDecodeResult.Corrupt
            version == 2 -> read(withoutIcons(withoutSources(JsonObject(root - ADDED_IN_V3))))
            !root.keys.containsAll(ADDED_IN_V3) -> BackupDecodeResult.Corrupt
            version == 3 -> read(withoutIcons(withoutSources(root)))
            // 没有来源要写成 null；整个键缺了当损坏，不然恢复会悄悄丢掉来源。
            !everyRowHas(root, SOURCED_LISTS, SOURCE_KEY) -> BackupDecodeResult.Corrupt
            version == 4 -> read(withoutIcons(root))
            // 图标同理：整个键缺了当损坏，不然恢复会悄悄换掉用户选的图标。
            !everyRowHas(root, ICONED_LISTS, ICON_KEY) -> BackupDecodeResult.Corrupt
            else -> read(root)
        }
    }

    private fun withoutSources(root: JsonObject) = without(root, SOURCED_LISTS, SOURCE_KEY)

    private fun withoutIcons(root: JsonObject) = without(root, ICONED_LISTS, ICON_KEY)

    /** 把 [lists] 里每一行的 [rowKey] 去掉。 */
    private fun without(root: JsonObject, lists: List<String>, rowKey: String): JsonObject = JsonObject(
        root.mapValues { (key, value) ->
            if (key !in lists || value !is JsonArray) {
                value
            } else {
                JsonArray(value.map { row -> if (row is JsonObject) JsonObject(row - rowKey) else row })
            }
        },
    )

    private fun everyRowHas(root: JsonObject, lists: List<String>, rowKey: String): Boolean = lists.all { key ->
        (root[key] as? JsonArray)?.all { row -> row is JsonObject && rowKey in row } == true
    }

    private fun read(root: JsonObject) = BackupDecodeResult.Ok(json.decodeFromJsonElement(BackupSnapshot.serializer(), root))
}
