package app.tally.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** F21-2、F21-3：备份页上“上次备份”那一行。真的 MainActivity 和账本中心，系统的选文件界面是假的。全部假数据。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class BackupFreshnessUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    private val day = 24 * 3600_000L
    private val hint = "手机丢了或卸载，账会跟着没"

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private fun openBackupPage() {
        h.launch()
        h.see("首页", homeTab)
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("从文件恢复"))
    }

    // F21-2、F21-3：从没备份过：写明，并且多一句警示
    @Test
    fun `never backed up shows the line and the warning`() {
        openBackupPage()

        h.see("从没备份过", hasText("上次备份：还没备份过"))
        h.see("警示", hasText(hint))
    }

    // F21-2：备份成功后这一行马上变成“今天”，警示消失
    @Test
    fun `a backup just made shows today and drops the warning`() {
        openBackupPage()
        h.see("从没备份过", hasText("上次备份：还没备份过"))

        h.pick("备份到文件", tmp.newFile("f21.json"))

        h.see("备份完成", hasText("已备份到文件"))
        h.see("今天", hasText("上次备份：今天"))
        assertEquals("警示该消失", 0, h.count(hasText(hint)))
        assertEquals("旧的一行该消失", 0, h.count(hasText("上次备份：还没备份过")))
    }

    // F21-3：6 天前不警示
    @Test
    fun `six days ago shows the count without a warning`() {
        h.files.now -= 6 * day
        runBlocking { h.hub.markBackedUp() }
        h.files.now += 6 * day

        openBackupPage()

        h.see("6 天前", hasText("上次备份：6 天前", substring = true))
        assertEquals(0, h.count(hasText(hint)))
    }

    // F21-3：8 天前警示
    @Test
    fun `eight days ago shows the count and the warning`() {
        h.files.now -= 8 * day
        runBlocking { h.hub.markBackedUp() }
        h.files.now += 8 * day

        openBackupPage()

        h.see("8 天前", hasText("上次备份：8 天前", substring = true))
        h.see("警示", hasText(hint))
    }
}
