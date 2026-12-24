package app.tally.core.safety

import app.tally.core.safety.ManifestViolation.ForbiddenPermission
import org.junit.Assert.assertEquals
import org.junit.Test

/** M36-07：短信、彩信权限一律不许申请，清单检查和安装包检查都要拦下。 */
class SmsPermissionPolicyTest {
    private val sms = listOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH").map { "android.permission.$it" }

    private val clean: String =
        requireNotNull(javaClass.getResource("/safety/manifest-clean.xml")) { "缺少测试夹具 manifest-clean.xml" }.readText()

    @Test
    fun `each SMS permission is a violation in a manifest, both element names`() {
        for (name in sms) {
            for (element in listOf("uses-permission", "uses-permission-sdk-23")) {
                val xml = clean.replace("<!--EXTRA_PERMISSIONS-->", """<$element android:name="$name" />""")
                assertEquals("$element $name", listOf(ForbiddenPermission(name)), ManifestPolicy.check(xml))
            }
        }
    }

    @Test
    fun `each SMS permission is a violation in the APK permission dump`() {
        for (name in sms) {
            val dump = "package: app.tally\nuses-permission: name='android.permission.USE_BIOMETRIC'\nuses-permission: name='$name'\n"
            assertEquals(name, listOf(ForbiddenPermission(name)), AaptPermissions.check(dump))
        }
    }

    @Test
    fun `a listener service protected by the bind permission is not a violation`() {
        val xml = clean.replace(
            "</application>",
            """<service android:name=".L" android:exported="true" android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" /></application>""",
        )
        assertEquals(emptyList<ManifestViolation>(), ManifestPolicy.check(xml))
        assertEquals(false, ManifestPolicy.isForbidden("android.permission.POST_NOTIFICATIONS"))
    }
}
