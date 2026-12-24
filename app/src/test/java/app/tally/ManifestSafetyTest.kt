package app.tally

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.safety.DataExtractionRulesPolicy
import app.tally.core.safety.ManifestPolicy
import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/** 检查真实合并后的调试版清单：不联网、不备份、不读存储，并且换机/云备份规则排除全部数据。 */
@RunWith(AndroidJUnit4::class)
class ManifestSafetyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // W1-08
    @Test
    fun `merged debug manifest requests no forbidden permission`() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertEquals("app.tally.debug", info.packageName)
        val requested = (info.requestedPermissions ?: emptyArray()).toSet()
        assertEquals(emptySet<String>(), requested.filter(ManifestPolicy::isForbidden).toSet())
    }

    // F21-8（8.8）：自动备份只用系统的“选择文件夹”授权，不加任何权限：合并后的权限和 0.17.0 一模一样。
    // 真要加权限时先改 PRD，再改这份名单。
    @Test
    fun `merged permissions are exactly the 0_17_0 set`() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = (info.requestedPermissions ?: emptyArray()).toSet()
        val recorded017 = setOf(
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.USE_BIOMETRIC",
            "android.permission.USE_FINGERPRINT",
            "app.tally.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        assertEquals(recorded017, requested)
        assertEquals(false, "android.permission.INTERNET" in requested)
    }

    // W1-09
    @Test
    fun `backup flag is not set`() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    // W1-15
    @Test
    fun `real data extraction rules resource excludes everything`() {
        val text = serialise(context.resources.getXml(R.xml.data_extraction_rules))
        assertEquals(emptyList<Any>(), DataExtractionRulesPolicy.check(text))
    }

    // W1-15
    @Test
    fun `merged manifest points dataExtractionRules at that resource`() {
        val manifest = mergedManifest()
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val application = doc.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        val ref = application.getAttributeNS(ANDROID_NS, "dataExtractionRules")
        assertEquals("@xml/data_extraction_rules", ref)
        val (type, name) = ref.removePrefix("@").split("/", limit = 2)
        val id = context.resources.getIdentifier(name, type, context.packageName)
        assertNotEquals(0, id)
        assertEquals(R.xml.data_extraction_rules, id)
    }

    /** AGP 写给 Robolectric 的配置里记录了它用的合并后清单。 */
    private fun mergedManifest(): File {
        val props = Properties()
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("com/android/tools/test_config.properties")) {
            "找不到 AGP 生成的 test_config.properties：需要 unitTests.isIncludeAndroidResources = true"
        }
        stream.use(props::load)
        val path = requireNotNull(props.getProperty("android_merged_manifest")) { "test_config.properties 里没有 android_merged_manifest" }
        return File(path).also { check(it.isFile) { "合并后清单不存在：$it" } }
    }

    private fun serialise(parser: XmlResourceParser): String = buildString {
        parser.use {
            var event = it.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        append('<').append(it.name)
                        for (i in 0 until it.attributeCount) {
                            append(' ').append(it.getAttributeName(i)).append("=\"")
                                .append(escape(it.getAttributeValue(i))).append('"')
                        }
                        append('>')
                    }
                    XmlPullParser.END_TAG -> append("</").append(it.name).append('>')
                }
                event = it.next()
            }
        }
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
