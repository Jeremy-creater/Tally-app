package app.tally.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.data.inMemoryDb
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 从“设置”进入“导出 CSV”；选本月/上月/全部时显示对应的日期范围和默认文件名（“今天”固定为 2026-12-08）。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ExportScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    private fun open() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.openFromSettings("导出 CSV")
        rule.waitForNode(tappable("本月"))
    }

    @Test
    fun `range choices map to dates and default file names`() {
        open()
        rule.waitForNode(hasText("2026-12-01 至 2026-12-31"))
        rule.waitForNode(hasText("文件名：tally-2026-12.csv"))

        rule.onNode(tappable("上月")).performClick()
        rule.waitForNode(hasText("2026-11-01 至 2026-11-30"))
        rule.waitForNode(hasText("文件名：tally-2026-11.csv"))

        rule.onNode(tappable("全部")).performClick()
        rule.waitForNode(hasText("全部账目"))
        rule.waitForNode(hasText("文件名：tally-all-2026-12-08.csv"))

        rule.onNode(tappable("自定义")).performClick()
        rule.waitForNode(tappable("开始 2026-12-01"))
        rule.waitForNode(tappable("结束 2026-12-08"))
        rule.waitForNode(hasText("文件名：tally-2026-12-01_2026-12-08.csv"))
        rule.waitForNode(tappable("选择保存位置并导出"))
    }
}
