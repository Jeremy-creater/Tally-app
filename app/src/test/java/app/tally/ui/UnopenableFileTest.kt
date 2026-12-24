package app.tally.ui

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.BackupRepository
import app.tally.data.ExportRepository
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.IOException

/** 一个什么文件都打不开的文件来源：系统在这种情况下给的是“空”，不是异常。 */
class NothingOpensProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? = null
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** FX-7 守卫：文件打不开时备份、导出、恢复都报错，账目不变。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class UnopenableFileTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()
    private val uri = Uri.parse("content://app.tally.test.nothing/file")
    private val resolver get() = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val backup get() = BackupRepository(db, resolver, clock = { UiFixture.now })

    @Before
    fun register() {
        Robolectric.setupContentProvider(NothingOpensProvider::class.java, "app.tally.test.nothing")
        runBlocking { UiFixture.seedFDec(db) }
    }

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun expectCannotOpen(block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("cannot open $uri", e.message)
        }
    }

    @Test
    fun `repositories throw IOException and keep the data`() {
        assertNull(resolver.openOutputStream(uri, "wt"))
        val before = runBlocking { backup.snapshot() }
        expectCannotOpen { backup.writeTo(uri) }
        expectCannotOpen { backup.readFrom(uri) }
        expectCannotOpen { ExportRepository(db, resolver, UiFixture.zone).export(uri, null) }
        assertEquals(before, runBlocking { backup.snapshot() })
    }

    @Test
    fun `the screens say what failed and keep the data`() {
        val before = runBlocking { backup.snapshot() }
        val picker = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = picker
        }
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TallyApp(UiFixture.container(db)) }
        }
        rule.waitForNode(homeTab)
        rule.openFromSettings("备份与恢复")
        rule.waitForNode(tappable("备份到文件"))

        rule.onNode(tappable("备份到文件")).performClick()
        rule.waitForNode(hasText("备份失败：没能写入这个文件，请换个位置再试"))
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("没能读取这个文件"))

        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForNode(selectedTab("设置"))
        rule.openFromSettings("导出 CSV")
        rule.waitForNode(tappable("选择保存位置并导出"))
        rule.onNode(tappable("选择保存位置并导出")).performClick()
        rule.waitForNode(hasText("导出失败：没能写入这个文件，请换个位置再试"))

        assertEquals(before, runBlocking { backup.snapshot() })
    }
}
