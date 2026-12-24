package app.tally.core.safety

/** 清单无法解析或不是 App 清单：一律当作不合格，绝不当成“没问题”。 */
class ManifestParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 清单里违反“不联网、数据只在本机”规则的一条问题。 */
sealed interface ManifestViolation {
    val message: String

    data class ForbiddenPermission(val permission: String) : ManifestViolation {
        override val message: String get() = "清单申请了禁止的权限：$permission"
    }

    data object AllowBackupNotFalse : ManifestViolation {
        override val message: String get() = "application 的 android:allowBackup 必须明确写成 false（不写时安卓默认允许备份）"
    }

    data object MissingDataExtractionRules : ManifestViolation {
        override val message: String get() = "application 缺少 android:dataExtractionRules（Android 12 起控制云备份和换机迁移）"
    }
}

/** 检查合并后的 AndroidManifest.xml：不联网、不读存储、不碰短信、不开相机、不允许备份、必须有换机/云备份排除规则。 */
object ManifestPolicy {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    private val FORBIDDEN_EXACT = setOf(
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        // 拍照走系统相机，不自己开相机
        "android.permission.CAMERA",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        // 自动记账只读通知，不碰短信和彩信
        "android.permission.READ_SMS",
        "android.permission.RECEIVE_SMS",
        "android.permission.SEND_SMS",
        "android.permission.RECEIVE_MMS",
        "android.permission.RECEIVE_WAP_PUSH",
    )
    private const val FORBIDDEN_PREFIX = "android.permission.READ_MEDIA_"

    private val PERMISSION_ELEMENTS = setOf("uses-permission", "uses-permission-sdk-23")

    fun isForbidden(permission: String): Boolean =
        permission in FORBIDDEN_EXACT || permission.startsWith(FORBIDDEN_PREFIX)

    fun check(manifestXml: String): List<ManifestViolation> {
        val root = try {
            SafeXml.parse(manifestXml).documentElement
        } catch (e: Exception) {
            throw ManifestParseException("清单无法解析：${e.message}", e)
        }
        if (root.localName != "manifest") throw ManifestParseException("根元素不是 <manifest>，而是 <${root.localName}>")
        val children = SafeXml.childElements(root)
        val application = children.singleOrNull { it.localName == "application" }
            ?: throw ManifestParseException("清单里没有唯一的 <application> 元素")

        val violations = mutableListOf<ManifestViolation>()
        children.asSequence()
            .filter { it.localName in PERMISSION_ELEMENTS }
            .map { it.getAttributeNS(ANDROID_NS, "name") }
            .filter(::isForbidden)
            .distinct()
            .mapTo(violations) { ManifestViolation.ForbiddenPermission(it) }

        if (application.getAttributeNS(ANDROID_NS, "allowBackup") != "false") {
            violations += ManifestViolation.AllowBackupNotFalse
        }
        if (application.getAttributeNS(ANDROID_NS, "dataExtractionRules").isBlank()) {
            violations += ManifestViolation.MissingDataExtractionRules
        }
        return violations
    }
}
