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

/** M35-15：清空和恢复的确认框说清楚自动记账的数据会怎样。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class AutoRecordBackupTextTest {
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

    private fun open(menuItem: String) {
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
        if (menuItem == "设置") rule.openTab(menuItem) else rule.openFromSettings(menuItem)
    }

    private fun inDialog(text: String) =
        rule.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size

    @Test
    fun `the wipe dialog says pending and unrecognized go and merchant settings stay`() {
        open("设置")
        rule.waitForNode(tappable("清空全部记录"))
        rule.onNode(tappable("清空全部记录")).performScrollTo().performClick()
        rule.waitForNode(hasText("清空后无法恢复", substring = true))

        assertEquals(1, inDialog("待确认的账和没认出的通知也会删除"))
        assertEquals(1, inDialog("商户记住的分类和信任会保留"))
        assertEquals(1, inDialog("周期账和预算会保留"))
    }

    @Test
    fun `restoring a v1 or v2 file warns that merchant settings and pending will be empty, a v3 file does not`() {
        val v1 = tmp.newFile("v1.json")
        File("../core/src/test/resources/backup/v1-sample.json").copyTo(v1, overwrite = true)
        val v2 = tmp.newFile("v2.json")
        File("../core/src/test/resources/backup/v2-sample.json").copyTo(v2, overwrite = true)
        val v3 = tmp.newFile("v3.json")
        runBlocking {
            UiFixture.seedFDec(db)
            BackupRepository(db, resolver, clock = { UiFixture.now }).writeTo(Uri.fromFile(v3))
        }
        open("备份与恢复")
        rule.waitForNode(tappable("从文件恢复"))
        val before = runBlocking { BackupRepository(db, resolver, clock = { 1L }).snapshot() }

        for ((file, lacksAuto, lacksBudgets) in listOf(Triple(v3, 0, 0), Triple(v2, 1, 0), Triple(v1, 1, 1))) {
            picked = file
            rule.onNode(tappable("从文件恢复")).performClick()
            rule.waitForNode(hasText("会覆盖现有数据", substring = true))
            assertEquals(file.name, lacksAuto, inDialog("恢复后商户设置和待确认的账是空的"))
            assertEquals(file.name, lacksBudgets, inDialog("恢复后手机里不会有任何预算和周期账"))
            rule.onNode(tappable("取消")).performClick()
            rule.waitUntil(5_000) { rule.onAllNodes(hasText("会覆盖现有数据", substring = true)).fetchSemanticsNodes().isEmpty() }
            assertEquals(file.name, before, runBlocking { BackupRepository(db, resolver, clock = { 1L }).snapshot() })
        }
    }
}
