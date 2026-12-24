package app.tally.ui

import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.backup.AppBackupCodec
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.data.IncomingNotification
import app.tally.data.IngestResult
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.notify.WECHAT
import app.tally.ui.settings.WIPE_INPUT_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M6-8.14（决策 15）：每个跟着账本走的页面，先在生活账本里打开过（它的界面状态已经建好），切到旅行账本再打开、
 * 做一次修改——改动只落到旅行账本，生活账本的库一行都不变，页面上看到的是旅行账本的东西。
 * 一个页面一个用例，表和测试矩阵里的一一对应。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class LedgerScopedViewModelTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val bName = "旅行账本"
    private val bFile = "ledger_2.db"
    private val t = UiFixture.at(2026, 12, 8, 9, 30)

    private fun pay(id: Long, yuan: String) = h.on(id) { l ->
        l.notifications.setEnabled(true)
        val r = l.notifications.ingest(IncomingNotification(WECHAT, "微信支付", "已支付¥$yuan", whenMillis = t, postTime = t))
        l.notifications.setEnabled(false)
        r
    }

    /**
     * A = 生活账本：F-DEC，加一笔备注 A-only（1.00），一笔待确认 3.00，自动记账关。
     * B = 旅行账本：一笔 9.99 备注 B1、打了标签“旅行”，一笔待确认 2.00。
     */
    private fun seed(): Long {
        h.on(1) { UiFixture.seedFDec(it.db) }
        h.add(1, 100, note = "A-only")
        assertEquals(IngestResult.Pending, pay(1, "3.00"))
        val b = h.create(bName)
        assertEquals(2L, b)
        h.add(b, 999, note = "B1", tags = setOf("旅行"))
        assertEquals(IngestResult.Pending, pay(b, "2.00"))
        return b
    }

    /** 先在 A 里打开 [open]，回首页，切到 B，再打开并做 [changeInB]；最后检查 A 的库一点没变。 */
    private fun row(open: () -> Unit, changeInB: () -> Unit) {
        seed()
        h.launch()
        h.see("首页", homeTab)
        open()
        h.goHome()
        val a = h.files.dump(TALLY)
        h.switchLedger("生活账本", bName)
        open()
        changeInB()
        assertEquals("生活账本不该变", a, h.files.dump(TALLY))
    }

    private fun names(file: String, table: String): List<String> = h.files.raw(file) { db ->
        db.rawQuery("SELECT name FROM `$table` ORDER BY name", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    private val nameField = hasSetTextAction() and hasText("名称")

    private fun typeName(text: String) {
        h.see("名称输入框", nameField)
        rule.onNode(nameField).performTextReplacement(text)
        h.tap("确定", tappable("确定"))
    }

    @Test
    fun `M6-8_14 categories - renaming in B leaves A's 三餐`() = row(
        open = {
            rule.openFromSettings("分类管理")
            h.see("分类管理", tappable("餐饮"))
        },
        changeInB = {
            h.tap("餐饮", tappable("餐饮"))
            rule.onNode(hasScrollAction()).performScrollToNode(tappable("三餐"))
            h.tap("三餐", tappable("三餐"))
            h.tap("改名", tappable("改名"))
            typeName("早午晚")
            h.until("B 有早午晚") { "早午晚" in names(bFile, "category") }
            assertEquals(false, "三餐" in names(bFile, "category"))
            assertEquals(true, "三餐" in names(TALLY, "category"))
        },
    )

    @Test
    fun `M6-8_14 tags - a tag added in B exists in B only`() = row(
        open = {
            rule.openFromSettings("标签管理")
            h.see("标签管理", tappable("添加标签"))
        },
        changeInB = {
            h.tap("添加标签", tappable("添加标签"))
            typeName("出差")
            h.until("B 有出差") { "出差" in names(bFile, "tag") }
            assertEquals(false, "出差" in names(TALLY, "tag"))
        },
    )

    @Test
    fun `M6-8_14 settings - a rate saved in B is stored in B only`() {
        val usd = hasSetTextAction() and hasText("1 美元 = ? 元")
        row(
            open = {
                rule.openFromSettings("汇率")
                h.see("汇率页", usd)
            },
            changeInB = {
                rule.onNode(usd).performTextInput("7.10")
                h.tap("保存", tappable("保存"))
                h.until("B 存下汇率") { h.files.setting(bFile, "rate.USD") == "7100000" }
                assertEquals(null, h.files.setting(TALLY, "rate.USD"))
            },
        )
    }

    @Test
    fun `M6-8_14 recurring - a rule added in B is in B only`() {
        val amount = hasSetTextAction() and hasText("金额", substring = true)
        row(
            open = {
                rule.openFromSettings("周期账")
                h.see("周期账", tappable("新增周期账"))
            },
            changeInB = {
                h.tap("新增周期账", tappable("新增周期账"))
                h.see("金额", amount)
                rule.onNode(amount).performScrollTo().performTextReplacement("3000")
                for (text in listOf("交通", "车贷", "保存")) {
                    h.see(text, tappable(text))
                    rule.onNode(tappable(text)).performScrollTo().performClick()
                    rule.waitForIdle()
                }
                h.until("B 有一条周期账") { h.files.count(bFile, "recurring_rule") == 1 }
                assertEquals(0, h.files.count(TALLY, "recurring_rule"))
            },
        )
    }

    @Test
    fun `M6-8_14 search - B's search finds B1 and not A-only`() {
        val box = hasSetTextAction()
        val aOnly = hasText("-1.00", substring = true) and !hasSetTextAction()
        val b1 = hasText("-9.99", substring = true) and !hasSetTextAction()
        row(
            open = {
                rule.openSearch()
                h.see("搜索框", box)
            },
            changeInB = {
                rule.onNode(box).performTextReplacement("B1")
                h.see("B1", b1)
                rule.onNode(box).performTextReplacement("A-only")
                h.until("B1 不再列出") { h.count(b1) == 0 }
                Thread.sleep(300)
                rule.waitForIdle()
                assertEquals("B 里搜不到 A-only", 0, h.count(aOnly))
            },
        )
    }

    @Test
    fun `M6-8_14 tagView - tag 旅行 in B lists B1 only`() {
        val b1 = hasText("-9.99", substring = true)
        val taxi = hasText("-25.50", substring = true)
        row(
            open = {
                rule.openFromReport("按标签")
                h.see("标签列表", tappable("旅行"))
            },
            changeInB = {
                h.tap("旅行", tappable("旅行"))
                h.see("B1", b1)
                assertEquals("B 里不该有 A 的打车", 0, h.count(taxi))
            },
        )
    }

    @Test
    fun `M6-8_14 pending - confirming in B records into B only`() {
        val badge = hasText("待确认 1 笔")
        row(
            open = {
                h.tap("待确认", badge)
                h.see("待确认页", tappable("确认记账"))
            },
            changeInB = {
                h.see("B 的 2.00", hasText("2.00", substring = true))
                assertEquals("B 里不该有 A 的 3.00", 0, h.count(hasText("3.00", substring = true) and !hasText("2.00", substring = true)))
                h.tap("确认记账", tappable("确认记账"))
                h.until("B 记上一笔") { h.files.cents(bFile).contains(200L) }
                assertEquals(0, h.files.count(bFile, "pending_payment"))
                assertEquals(1, h.files.count(TALLY, "pending_payment"))
            },
        )
    }

    @Test
    fun `M6-8_14 autoRecord - the switch in B turns on B's auto-record only`() {
        val switch = tappable("开启自动记账")
        row(
            open = {
                kotlinx.coroutines.runBlocking { checkNotNull(h.hub.registry).setTarget(2) }
                rule.openFromSettings("自动记账")
                h.see("开关", switch)
            },
            changeInB = {
                rule.onNode(switch).performScrollTo().performClick()
                h.until("B 的开关打开") { h.files.setting(bFile, "auto.enabled") == "true" }
                assertEquals("false", h.files.setting(TALLY, "auto.enabled"))
            },
        )
    }

    @Test
    fun `M6-8_14 months - each ledger keeps its own month`() {
        seed()
        h.launch()
        h.see("首页", homeTab)
        rule.onNodeWithContentDescription("上一月").performClick()
        h.see("A 在 11 月", hasText("2026年11月"))
        val a = h.files.dump(TALLY)

        h.switchLedger("生活账本", bName)
        h.see("B 在 12 月", hasText("2026年12月"))
        assertEquals(0, h.count(hasText("2026年11月")))

        h.switchLedger(bName, "生活账本")
        h.see("A 还在 11 月", hasText("2026年11月"))
        assertEquals(a, h.files.dump(TALLY))
    }

    @Test
    fun `M6-8_14 files - a backup made in B holds every ledger`() {
        val file = tmp.newFile("b.json")
        row(
            open = {
                rule.openFromSettings("备份与恢复")
                h.see("备份页", tappable("备份到文件"))
            },
            changeInB = {
                h.pick("备份到文件", file)
                h.see("已备份", hasText("已备份到文件"))
                val decoded = AppBackupCodec.decode(file.readText(Charsets.UTF_8)) as AppBackupDecodeResult.Full
                val books = decoded.backup.ledgers
                assertEquals(listOf("生活账本", bName), books.map { it.name })
                assertEquals(true, "A-only" in books[0].cashbook!!.entries.map { it.note })
                assertEquals(listOf("B1"), books[1].cashbook!!.entries.map { it.note })
            },
        )
    }

    @Test
    fun `M6-8_14 wipe - wiping in B empties B only`() = row(
        open = {
            rule.openTab("设置")
            h.see("清空按钮", tappable("清空全部记录"))
        },
        changeInB = {
            h.see("清空按钮", tappable("清空全部记录"))
            rule.onNode(tappable("清空全部记录")).performScrollTo().performClick()
            h.tap("继续", tappable("继续"))
            h.see("输入框", hasTestTag(WIPE_INPUT_TAG))
            rule.onNode(hasTestTag(WIPE_INPUT_TAG)).performScrollTo().performTextInput("清空")
            rule.waitForIdle()
            h.tap("清空", tappable("清空") and !hasSetTextAction())
            h.until("B 清空了") { h.files.count(bFile, "entry") == 0 }
            assertEquals(11, h.files.count(TALLY, "entry"))
        },
    )
}
