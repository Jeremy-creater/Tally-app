package app.tally.core.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** 读备份文件（任意版本）的结果。 */
sealed interface AppBackupDecodeResult {
    /** 第 6、7 版：整机备份（第 6 版读出来已经换成第 7 版的写法）。 */
    data class Full(val backup: AppBackup) : AppBackupDecodeResult

    /** 第 1～5 版：只有一本收支账本。 */
    data class Legacy(val snapshot: BackupSnapshot) : AppBackupDecodeResult

    /** 不是完整的 JSON，或者缺字段、字段值类型不对。 */
    data object Corrupt : AppBackupDecodeResult

    /** 是 JSON，但不是 Tally 的备份。 */
    data object NotTallyBackup : AppBackupDecodeResult
    data class NewerVersion(val version: Int) : AppBackupDecodeResult
    data class UnsupportedVersion(val version: Int) : AppBackupDecodeResult

    /** 加密的备份，还没给密码。 */
    data object NeedsPassword : AppBackupDecodeResult

    /** 给了密码但解不开：密码不对，或者文件被改过。 */
    data object WrongPassword : AppBackupDecodeResult
}

/**
 * 整机备份和文件（UTF-8 文本的 JSON）互转。第 1～5 版交给 [BackupCodec] 读，第 6 版起在这里读。
 * [decode] 从不抛异常。内容前后对不对得上不在这里查，见 [AppBackupValidator]。
 */
object AppBackupCodec {
    private const val FIRST_FULL_VERSION = 6
    private const val MINOR_TO_E8 = 1_000_000L
    /** 第 6～8 版的价格是放大 1e6 的 `priceE6`，第 9 版起是放大 1e8 的 `priceE8`。 */
    private const val PRICE_E6_TO_E8 = 100L

    private val json = Json {
        encodeDefaults = true
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun encode(backup: AppBackup): String = json.encodeToString(AppBackup.serializer(), backup)

    /** 整机备份加密后写成文件文本（PRD F17）。 */
    fun encodeEncrypted(backup: AppBackup, password: String, iterations: Int = BackupCrypto.DEFAULT_ITERATIONS): String =
        BackupCrypto.encrypt(encode(backup), password, iterations)

    /** 读备份文本。加密的备份要给 [password]；明文备份给了密码也照常读。 */
    fun decode(text: String, password: String? = null): AppBackupDecodeResult = try {
        decryptThenDecode(text, password)
    } catch (e: Exception) {
        AppBackupDecodeResult.Corrupt
    } catch (e: StackOverflowError) {
        // 嵌套得极深的坏文件
        AppBackupDecodeResult.Corrupt
    }

    private fun decryptThenDecode(text: String, password: String?): AppBackupDecodeResult {
        if (!BackupCrypto.isEncrypted(text)) return decodeChecked(text)
        if (password == null) return AppBackupDecodeResult.NeedsPassword
        return when (val d = BackupCrypto.decrypt(text, password)) {
            is BackupDecrypt.Ok -> if (BackupCrypto.isEncrypted(d.text)) AppBackupDecodeResult.Corrupt else decodeChecked(d.text)
            BackupDecrypt.WrongPasswordOrDamaged -> AppBackupDecodeResult.WrongPassword
            BackupDecrypt.Damaged, BackupDecrypt.NotEncrypted -> AppBackupDecodeResult.Corrupt
            is BackupDecrypt.NewerVersion -> AppBackupDecodeResult.NewerVersion(d.version)
        }
    }

    private fun decodeChecked(text: String): AppBackupDecodeResult {
        val root = json.parseToJsonElement(text) as? JsonObject ?: return AppBackupDecodeResult.Corrupt
        val magic = root["magic"] as? JsonPrimitive
        if (magic == null || !magic.isString || magic.content != BackupSnapshot.MAGIC) return AppBackupDecodeResult.NotTallyBackup
        val version = (root["formatVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: return AppBackupDecodeResult.Corrupt
        return when {
            version > AppBackup.FORMAT_VERSION -> AppBackupDecodeResult.NewerVersion(version)
            version < 1 -> AppBackupDecodeResult.UnsupportedVersion(version)
            version < FIRST_FULL_VERSION -> legacy(text)
            !cashbooksComplete(root) -> AppBackupDecodeResult.Corrupt
            // 类里没有默认值的键缺了，这里会抛异常（magic、formatVersion 上面已经查过）。
            version == 6 -> AppBackupDecodeResult.Full(decodeJson(upgradeFrom8(upgradeFrom7(upgradeFrom6(root)))))
            version == 7 -> AppBackupDecodeResult.Full(decodeJson(upgradeFrom8(upgradeFrom7(root))))
            version == 8 -> AppBackupDecodeResult.Full(decodeJson(upgradeFrom8(root)))
            else -> AppBackupDecodeResult.Full(decodeJson(root))
        }
    }

    private fun decodeJson(root: JsonObject): AppBackup = json.decodeFromJsonElement(AppBackup.serializer(), root)

    /**
     * 第 7 版的整机备份没有资金记录，兑换也没有来源和去向：补上空的 `cash`，每笔兑换的 `fromExternal`、`toExternal` 都当 true
     * （来自账本外、去向账本外：不动任何现金和净转入）。
     */
    private fun upgradeFrom7(root: JsonObject): JsonObject {
        fun exchange(e: JsonElement): JsonElement {
            val o = e as? JsonObject ?: return e
            return JsonObject(o + ("fromExternal" to JsonPrimitive(true)) + ("toExternal" to JsonPrimitive(true)))
        }
        fun ledger(l: JsonElement): JsonElement {
            val lo = l as? JsonObject ?: return l
            val invest = lo["invest"] as? JsonObject ?: return lo
            val exchanges = invest["exchanges"] as? JsonArray ?: return lo
            val newInvest = JsonObject(invest + ("exchanges" to JsonArray(exchanges.map(::exchange))) + ("cash" to JsonArray(emptyList())))
            return JsonObject(lo + ("invest" to newInvest))
        }
        val ledgers = root["ledgers"] as? JsonArray ?: return root
        return JsonObject(root + ("ledgers" to JsonArray(ledgers.map(::ledger))) + ("formatVersion" to JsonPrimitive(8)))
    }

    /**
     * 第 8 版的价格 `priceE6` 换成 `priceE8`（乘 100），旧文件里多出来的 `priceE8` 丢掉。
     * `priceE6` 缺了或不是整数的不补，解码时按损坏处理；乘完放不进整数的同 [upgradeFrom6]。
     */
    private fun upgradeFrom8(root: JsonObject): JsonObject {
        fun price(row: JsonElement): JsonElement {
            val o = row as? JsonObject ?: return row
            val rest = o.filterKeys { it != "priceE6" && it != "priceE8" }
            val e6 = (o["priceE6"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return JsonObject(rest)
            val e8 = try {
                Math.multiplyExact(e6, PRICE_E6_TO_E8)
            } catch (ex: ArithmeticException) {
                Long.MAX_VALUE
            }
            return JsonObject(rest + ("priceE8" to JsonPrimitive(e8)))
        }
        fun ledger(l: JsonElement): JsonElement {
            val lo = l as? JsonObject ?: return l
            var invest = lo["invest"] as? JsonObject ?: return lo
            for (list in listOf("trades", "prices")) {
                val rows = invest[list] as? JsonArray ?: continue
                invest = JsonObject(invest + (list to JsonArray(rows.map(::price))))
            }
            return JsonObject(lo + ("invest" to invest))
        }
        val ledgers = root["ledgers"] as? JsonArray ?: return root
        return JsonObject(root + ("ledgers" to JsonArray(ledgers.map(::ledger))) + ("formatVersion" to JsonPrimitive(AppBackup.FORMAT_VERSION)))
    }

    /**
     * 第 6 版的整机备份：换入金额 `toMinor` 是“分”，第 7 版起换成放大 1e8 的 `toE8`（乘 1e6）。
     * 乘完放不进整数的（文件被改坏了）原样留一个超范围的大数，交给 [AppBackupValidator] 报“超范围”。
     */
    private fun upgradeFrom6(root: JsonObject): JsonObject {
        fun exchange(e: JsonElement): JsonElement {
            val o = e as? JsonObject ?: return e
            val minor = (o["toMinor"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return o
            val e8 = try {
                Math.multiplyExact(minor, MINOR_TO_E8)
            } catch (ex: ArithmeticException) {
                Long.MAX_VALUE
            }
            return JsonObject(o.filterKeys { it != "toMinor" } + ("toE8" to JsonPrimitive(e8)))
        }
        fun ledger(l: JsonElement): JsonElement {
            val lo = l as? JsonObject ?: return l
            val invest = lo["invest"] as? JsonObject ?: return lo
            val exchanges = invest["exchanges"] as? JsonArray ?: return lo
            val newInvest = JsonObject(invest + ("exchanges" to JsonArray(exchanges.map(::exchange))))
            return JsonObject(lo + ("invest" to newInvest))
        }
        val ledgers = root["ledgers"] as? JsonArray ?: return root
        return JsonObject(root + ("ledgers" to JsonArray(ledgers.map(::ledger))) + ("formatVersion" to JsonPrimitive(7)))
    }

    /** 版本号在 1～5 之间时，[BackupCodec] 只会读出内容或者说损坏。 */
    private fun legacy(text: String): AppBackupDecodeResult = when (val r = BackupCodec.decode(text)) {
        is BackupDecodeResult.Ok -> AppBackupDecodeResult.Legacy(r.snapshot)
        else -> AppBackupDecodeResult.Corrupt
    }

    /**
     * 嵌进来的收支内容必须是完整的第 5 版。旧版本的项在 [BackupSnapshot] 里有默认值，
     * 只靠它解析会把缺掉的列表当成空的，所以每一本都交给 [BackupCodec] 按第 5 版的要求查一遍。
     */
    private fun cashbooksComplete(root: JsonObject): Boolean {
        val ledgers = root["ledgers"] as? JsonArray ?: return false
        return ledgers.all { ledger ->
            val cashbook = (ledger as? JsonObject)?.get("cashbook") as? JsonObject
            cashbook == null || isCurrentSnapshot(cashbook)
        }
    }

    private fun isCurrentSnapshot(cashbook: JsonObject): Boolean {
        val r = BackupCodec.decode(cashbook.toString())
        return r is BackupDecodeResult.Ok && r.snapshot.formatVersion == BackupSnapshot.FORMAT_VERSION
    }
}
