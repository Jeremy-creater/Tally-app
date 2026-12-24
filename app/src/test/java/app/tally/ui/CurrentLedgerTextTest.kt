package app.tally.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M6-10.15～10.17：备份页、导出页、清空确认框写明“当前账本：<名字>”，各自单独一行；
 * 原来的说明文字不变、仍各是一行。真文件、真 MainActivity，全部假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class CurrentLedgerTextTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private fun exact(text: String) = hasText(text, substring = false)

    /** 建“旅行”并切过去，打开 App 停在旅行的首页。 */
    private fun onTravel() {
        val b = h.create("旅行")
        h.switchTo(b)
        h.launch()
        h.see("旅行首页", ledgerButton("旅行"))
    }

    @Test
    fun `M6-10_15 backup page names the current ledger and the scope on separate lines`() {
        onTravel()
        rule.openFromSettings("备份与恢复")
        h.see("备份页", tappable("备份到文件"))

        h.see("当前账本一行", exact("当前账本：旅行"))
        h.see("范围一行", exact("备份全部账本（收支和投资），不含应用锁"))
        assertEquals(
            "原来的说明仍是单独一行、一字不改",
            1,
            h.count(exact("备份不包含应用锁密码、自动记账开关和没认出的通知；恢复后这台手机上的这几样不变。")),
        )
    }

    @Test
    fun `M6-10_16 export page names the current ledger`() {
        onTravel()
        rule.openFromSettings("导出 CSV")
        h.see("导出页", tappable("本月"))

        h.see("当前账本一行", exact("当前账本：旅行"))
    }

    @Test
    fun `M6-10_17 the wipe confirmation dialog names the current ledger`() {
        onTravel()
        rule.openTab("设置")
        h.see("清空按钮", tappable("清空全部记录"))
        rule.onNode(tappable("清空全部记录")).performScrollTo().performClick()
        rule.waitForIdle()
        h.see("确认框", exact("清空全部记录？"))

        h.see("当前账本一行", exact("当前账本：旅行"))
        listOf(
            "清空后无法恢复。建议先到「备份与恢复」备份一份。",
            "周期账和预算会保留。今天之前到期的、今天已经记过的周期账不会再补出来。",
            "自动记账里待确认的账和没认出的通知也会删除；商户记住的分类和信任会保留。",
        ).forEach { line -> assertEquals("原来的一行不变：$line", 1, h.count(exact(line))) }
        h.see("继续", tappable("继续"))
        h.see("取消", tappable("取消"))
    }
}
