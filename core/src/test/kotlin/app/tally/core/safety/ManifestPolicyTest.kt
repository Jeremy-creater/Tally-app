package app.tally.core.safety

import app.tally.core.safety.ManifestViolation.AllowBackupNotFalse
import app.tally.core.safety.ManifestViolation.ForbiddenPermission
import app.tally.core.safety.ManifestViolation.MissingDataExtractionRules
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.shuffle
import io.kotest.property.arbitrary.subsequence
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestPolicyTest {

    private val clean: String =
        requireNotNull(javaClass.getResource("/safety/manifest-clean.xml")) { "缺少测试夹具 manifest-clean.xml" }.readText()

    private fun withPermissions(vararg names: String, element: String = "uses-permission"): String =
        clean.replace(
            "<!--EXTRA_PERMISSIONS-->",
            names.joinToString("\n") { """<$element android:name="$it" />""" },
        )

    // W1-01
    @Test
    fun `clean manifest has no violations`() {
        assertEquals(emptyList<ManifestViolation>(), ManifestPolicy.check(clean))
    }

    // W1-02
    @Test
    fun `INTERNET is reported by name`() {
        val violations = ManifestPolicy.check(withPermissions("android.permission.INTERNET"))
        assertEquals(listOf(ForbiddenPermission("android.permission.INTERNET")), violations)
        assertTrue(violations.single().message.contains("android.permission.INTERNET"))
        assertTrue(violations.single().toString().contains("android.permission.INTERNET"))
    }

    // W1-03
    @Test
    fun `each forbidden permission is caught on its own`() {
        val forbidden = listOf(
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        )
        for (name in forbidden) {
            assertEquals(name, listOf(ForbiddenPermission(name)), ManifestPolicy.check(withPermissions(name)))
        }
    }

    // W1-04
    @Test
    fun `uses-permission-sdk-23 is scanned too`() {
        val xml = withPermissions("android.permission.INTERNET", element = "uses-permission-sdk-23")
        assertEquals(listOf(ForbiddenPermission("android.permission.INTERNET")), ManifestPolicy.check(xml))
    }

    // W1-05
    @Test
    fun `allowBackup absent is a violation because Android defaults it to true`() {
        val xml = clean.replace("""android:allowBackup="false"""", "")
        assertEquals(listOf(AllowBackupNotFalse), ManifestPolicy.check(xml))
    }

    // W1-05
    @Test
    fun `allowBackup true is a violation`() {
        val xml = clean.replace("""android:allowBackup="false"""", """android:allowBackup="true"""")
        assertEquals(listOf(AllowBackupNotFalse), ManifestPolicy.check(xml))
    }

    // W1-07
    @Test
    fun `malformed manifest fails closed`() {
        assertThrows(ManifestParseException::class.java) { ManifestPolicy.check("<manifest") }
    }

    // W1-07 (added): a document that is not a manifest at all must not read as "no violations"
    @Test
    fun `document without application element fails closed`() {
        assertThrows(ManifestParseException::class.java) {
            ManifestPolicy.check("""<manifest xmlns:android="http://schemas.android.com/apk/res/android"/>""")
        }
    }

    // W1-11
    @Test
    fun `missing dataExtractionRules is a violation`() {
        val xml = clean.replace("""android:dataExtractionRules="@xml/data_extraction_rules"""", "")
        assertEquals(listOf(MissingDataExtractionRules), ManifestPolicy.check(xml))
    }

    // W1-11
    @Test
    fun `empty dataExtractionRules is a violation`() {
        val xml = clean.replace("""android:dataExtractionRules="@xml/data_extraction_rules"""", """android:dataExtractionRules=""""")
        assertEquals(listOf(MissingDataExtractionRules), ManifestPolicy.check(xml))
    }

    // W1-06
    @Test
    fun `violations are exactly the requested forbidden permissions`(): Unit = runBlocking {
        val forbidden = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            // 第三期起短信权限也禁止（原来列在无害里）
            "android.permission.READ_SMS",
        )
        val benign = listOf(
            "android.permission.USE_BIOMETRIC",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.VIBRATE",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.SCHEDULE_EXACT_ALARM",
            "android.permission.WAKE_LOCK",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "app.tally.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        checkAll(Arb.subsequence(forbidden + benign)) { subset ->
            val violations = ManifestPolicy.check(withPermissions(*subset.toTypedArray()))
            val reported = violations.filterIsInstance<ForbiddenPermission>().map { it.permission }
            assertEquals(subset.toSet() intersect forbidden.toSet(), reported.toSet())
            assertEquals("each forbidden permission reported once", reported.size, reported.toSet().size)
            assertEquals("only permission violations on a clean application", reported.size, violations.size)
        }
    }

    @Test
    fun `isForbidden matches every READ_MEDIA permission, including future ones`() {
        assertTrue(ManifestPolicy.isForbidden("android.permission.READ_MEDIA_SOMETHING_NEW"))
        assertEquals(false, ManifestPolicy.isForbidden("android.permission.USE_BIOMETRIC"))
    }

    // S-01: 拍照走系统相机，不申请相机权限（F20-10）。
    @Test
    fun `CAMERA is reported by name`() {
        for (element in listOf("uses-permission", "uses-permission-sdk-23")) {
            val violations = ManifestPolicy.check(withPermissions("android.permission.CAMERA", element = element))
            assertEquals(element, listOf(ForbiddenPermission("android.permission.CAMERA")), violations)
            assertTrue(violations.single().message.contains("android.permission.CAMERA"))
        }
    }

    // S-02 law: the violations are exactly the forbidden names present, whatever the order.
    @Test
    fun `violation set equals the forbidden subset in any order`(): Unit = runBlocking {
        val forbidden = listOf("android.permission.CAMERA", "android.permission.INTERNET", "android.permission.READ_MEDIA_IMAGES")
        val allowed = listOf("android.permission.VIBRATE", "android.permission.USE_BIOMETRIC", "android.permission.POST_NOTIFICATIONS")
        checkAll(Arb.shuffle(forbidden + allowed), Arb.int(0..6)) { names, count ->
            val present = names.take(count)
            val violations = ManifestPolicy.check(withPermissions(*present.toTypedArray()))
            assertEquals(
                present.filter { it in forbidden }.toSet(),
                violations.map { (it as ForbiddenPermission).permission }.toSet(),
            )
        }
    }
}
