package app.tally

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.notify.ScreenRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/** 读屏服务在合并后清单和打包后配置里的声明（PRD F10-15、F10-16）。 */
@RunWith(AndroidJUnit4::class)
class ScreenServiceManifestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun service(): ServiceInfo? {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA,
        )
        return info.services.orEmpty().firstOrNull { it.name == "app.tally.notify.PaymentScreenService" }
    }

    /** 服务配置根标签上的属性。 */
    private fun config(): Map<String, String> {
        val id = context.resources.getIdentifier("screen_service", "xml", context.packageName)
        assertTrue("xml/screen_service 不存在", id != 0)
        context.resources.getXml(id).use { parser ->
            while (parser.next() != XmlPullParser.START_TAG) Unit
            assertEquals("accessibility-service", parser.name)
            return (0 until parser.attributeCount).associate { i ->
                val name = parser.getAttributeName(i)
                val res = parser.getAttributeResourceValue(androidNs, name, 0)
                name to if (res != 0) context.getString(res) else parser.getAttributeValue(i)
            }
        }
    }

    @Test
    fun `A-08 only the system can bind the service and it declares its config`() {
        val service = requireNotNull(service()) { "清单里没有读屏服务" }
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", service.permission)
        assertEquals("Tally 读屏记账", service.loadLabel(context.packageManager).toString())
        assertEquals(
            context.resources.getIdentifier("screen_service", "xml", context.packageName),
            service.metaData.getInt("android.accessibilityservice"),
        )
        val bound = context.packageManager.queryIntentServices(
            android.content.Intent("android.accessibilityservice.AccessibilityService").setPackage(context.packageName), 0,
        )
        assertEquals(listOf("app.tally.notify.PaymentScreenService"), bound.map { it.serviceInfo.name })
    }

    @Test
    fun `A-08 the service reads content of the listed apps and can do nothing else`() {
        val config = config()
        assertEquals("true", config["canRetrieveWindowContent"])
        assertEquals(ScreenRecognizer.packages, config["packageNames"]?.split(",")?.toSet())
        assertEquals(10, config.getValue("packageNames").split(",").size)
        for (absent in listOf("canPerformGestures", "canTakeScreenshot", "canRequestFilterKeyEvents", "canRequestTouchExplorationMode")) {
            assertTrue(absent, config[absent] == null || config[absent] == "false")
        }
        assertTrue(config["isAccessibilityTool"] == null || config["isAccessibilityTool"] == "false")
        // typeWindowStateChanged | typeWindowContentChanged
        assertEquals(0x820, Integer.decode(config.getValue("accessibilityEventTypes")))
        // flagIncludeNotImportantViews
        assertEquals(0x2, Integer.decode(config.getValue("accessibilityFlags")))
        val description = config.getValue("description")
        for (words in listOf("付款成功页", "账单详情页", "微信", "支付宝", "淘宝", "京东", "美团外卖", "拼多多", "抖音", "云闪付", "vivo 钱包", "这台手机", "不联网")) {
            assertTrue("说明里没有 $words", words in description)
        }
    }

    @Test
    fun `A-09 the app asks for no new permission`() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertEquals(PERMISSIONS_0_14_1, info.requestedPermissions.orEmpty().toSortedSet())
    }

    private companion object {
        val PERMISSIONS_0_14_1 = sortedSetOf(
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.USE_BIOMETRIC",
            "android.permission.USE_FINGERPRINT",
            "app.tally.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
    }
}
