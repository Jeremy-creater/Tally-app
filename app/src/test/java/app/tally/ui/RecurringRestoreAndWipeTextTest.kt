package app.tally.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.BackupRepository
import app.tally.data.entryDays
import app.tally.data.inMemoryDb
import app.tally.data.insertRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M23-10、M27-12 的界面部分：恢复后马上补记；清空确认框写明过去的周期账不会再补。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RecurringRestoreAndWipeTextTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val db = inMemoryDb()

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private fun open(menuItem: String, picked: () -> Uri? = { null }) {
        val picker = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(picked()))
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = picker
        }
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TallyApp(UiFixture.container(db)) }
        }
        rule.waitForNode(homeTab)
        if (menuItem == "设置") rule.openTab(menuItem) else rule.openFromSettings(menuItem)
    }

    @Test
    fun `restoring records the periods that came due since the backup`() {
        val file = tmp.newFile("backup.json")
        val source = inMemoryDb()
        runBlocking {
            source.insertRule("2026-09-15", handled = "2026-10-15")
            BackupRepository(source, ApplicationProvider.getApplicationContext<Context>().contentResolver, clock = { 1L })
                .writeTo(Uri.fromFile(file))
        }
        source.close()
        open("备份与恢复") { Uri.fromFile(file) }
        rule.waitForNode(tappable("从文件恢复"))

        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("会覆盖现有数据", substring = true))
        rule.onNode(tappable("恢复")).performClick()
        rule.waitForNode(hasText("已恢复", substring = true))

        assertEquals(listOf("2026-11-15"), runBlocking { db.entryDays() })
    }

    @Test
    fun `the wipe dialog says earlier recurring periods will not come back`() {
        open("设置")
        rule.waitForNode(tappable("清空全部记录"))
        rule.onNode(tappable("清空全部记录")).performScrollTo().performClick()
        rule.waitForNode(hasText("清空后无法恢复", substring = true))

        val said = hasText("今天之前到期的、今天已经记过的周期账不会再补出来", substring = true) and hasAnyAncestor(isDialog())
        assertEquals(1, rule.onAllNodes(said).fetchSemanticsNodes().size)
    }
}
