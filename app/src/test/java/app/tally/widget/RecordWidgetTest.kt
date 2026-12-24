package app.tally.widget

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.MainActivity
import app.tally.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 桌面小部件“记一笔”：系统能找到它，点它打开的是 App 的记账页（带 RECORD 动作），而且点击意图不可被改写。 */
@RunWith(AndroidJUnit4::class)
class RecordWidgetTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `W12-01 widget receiver is declared with its widget info`() {
        val found = app.packageManager.queryBroadcastReceivers(
            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(app.packageName),
            PackageManager.GET_META_DATA,
        )
        val receiver = found.map { it.activityInfo }.singleOrNull { it.name == RecordWidgetProvider::class.java.name }
        assertNotNull("清单里没有登记 RecordWidgetProvider：$found", receiver)
        assertEquals(R.xml.record_widget_info, receiver!!.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER))
    }

    @Test
    fun `W12-02 tapping the widget opens MainActivity with RECORD via an immutable PendingIntent`() {
        val shadowManager = shadowOf(AppWidgetManager.getInstance(app))
        val id = shadowManager.createWidget(RecordWidgetProvider::class.java, R.layout.widget_record)
        val tile = shadowManager.getViewFor(id).findViewById<View>(R.id.widget_record)
        assertNotNull(tile)

        // RemoteViews 设置点击时，把 PendingIntent 记在被点的视图上（系统内部的 pending_intent_tag）
        val tagId = Resources.getSystem().getIdentifier("pending_intent_tag", "id", "android")
        val pending = tile.getTag(tagId) as? PendingIntent
        assertNotNull("小部件上没有点击动作", pending)

        val shadowPending = shadowOf(pending)
        assertTrue("点击要打开界面", shadowPending.isActivity)
        assertTrue("点击意图必须是不可改写的（FLAG_IMMUTABLE）", shadowPending.isImmutable)
        val intent = shadowPending.savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(app.packageName, intent.component?.packageName)
        assertEquals("app.tally.action.RECORD", intent.action)
    }
}
