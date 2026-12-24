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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.export.DateRangeFilter
import app.tally.data.ExportRepository
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

/** FX-7 守卫：在导出页选范围后点导出，写出的文件只含这个范围的账。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ExportWriteTest {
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

    private var target: File? = null
    private val names = mutableListOf<Any?>()

    private val picker = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            names += input
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))
        }
    }

    private fun exportAndCheck(choice: String, from: LocalDate?, to: LocalDate?, rows: Int) {
        val file = tmp.newFile("$rows.csv").also { target = it }
        rule.onNode(tappable(choice)).performClick()
        rule.onNode(tappable("选择保存位置并导出")).performClick()
        rule.waitForNode(hasText("已导出 $rows 条"))

        // 表头一行 + 每笔一行
        assertEquals(rows + 1, file.readText(Charsets.UTF_8).trimEnd().lines().size)
        val expected = tmp.newFile("expected-$rows.csv")
        val range = from?.let { DateRangeFilter(it, to!!, UiFixture.zone) }
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        runBlocking { ExportRepository(db, resolver, UiFixture.zone).export(Uri.fromFile(expected), range) }
        assertArrayEquals(expected.readBytes(), file.readBytes())
    }

    @Test
    fun `the exported file holds exactly the chosen range`() {
        runBlocking { UiFixture.seedFDec(db) }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = picker
        }
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TallyApp(UiFixture.container(db)) }
        }
        rule.waitForNode(homeTab)
        rule.openFromSettings("导出 CSV")
        rule.waitForNode(tappable("本月"))

        exportAndCheck("本月", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 8)
        exportAndCheck("上月", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 1)
        exportAndCheck("全部", null, null, 10)
        assertEquals(listOf<Any?>("tally-2026-12.csv", "tally-2026-11.csv", "tally-all-2026-12-08.csv"), names)
    }
}
