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
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.BackupRepository
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** M23-11：恢复第一期的旧备份前，确认框说明恢复后没有预算和周期账；新备份不这么说。取消什么都不改。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class RestoreOldBackupWarningTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val db = inMemoryDb()
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private var picked: File? = null

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private val warning = "恢复后手机里不会有任何预算和周期账"

    private fun openBackupScreen() {
        val picker = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(picked)))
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
        rule.waitForNode(tappable("从文件恢复"))
    }

    private fun pickAndCancel(expectedWarnings: Int) {
        val before = runBlocking { BackupRepository(db, resolver, clock = { 1L }).snapshot() }
        rule.onNode(tappable("从文件恢复")).performClick()
        rule.waitForNode(hasText("会覆盖现有数据", substring = true))
        assertEquals(expectedWarnings, rule.onAllNodes(hasText(warning, substring = true) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size)
        rule.onNode(tappable("取消")).performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("会覆盖现有数据", substring = true)).fetchSemanticsNodes().isEmpty() }
        assertEquals(before, runBlocking { BackupRepository(db, resolver, clock = { 1L }).snapshot() })
    }

    @Test
    fun `only an old backup warns that no budgets or recurring rules will remain`() {
        val old = tmp.newFile("v1.json")
        File("../core/src/test/resources/backup/v1-sample.json").copyTo(old, overwrite = true)
        val new = tmp.newFile("v2.json")
        runBlocking {
            UiFixture.seedFDec(db)
            db.settingDao().put("budget.total", "500000")
            BackupRepository(db, resolver, clock = { UiFixture.now }).writeTo(Uri.fromFile(new))
        }
        openBackupScreen()

        picked = new
        pickAndCancel(expectedWarnings = 0)
        picked = old
        pickAndCancel(expectedWarnings = 1)
    }
}
