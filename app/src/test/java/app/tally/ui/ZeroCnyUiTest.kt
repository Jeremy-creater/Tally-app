package app.tally.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.entry.ValidEntry
import app.tally.core.money.Currency
import app.tally.data.EntryRepository
import app.tally.data.SettingsRepository
import app.tally.data.category
import app.tally.data.inMemoryDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** FX-1：记账页拒绝折成 0 分的外币账并说明原因；库里已有 0 分记录时首页照常打开。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class ZeroCnyUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val db = inMemoryDb()

    @After
    fun close() = db.close()

    @Test
    fun `US 1 cent at rate 0_4 shows a Chinese hint and cannot be saved`() {
        runBlocking { SettingsRepository(db).setRate(Currency.USD, 400_000) }
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        listOf(".", "0", "1").forEach { rule.onNode(tappable(it)).performClick() }
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("人民币")).performClick()
        rule.waitForNode(tappable("美元"))
        rule.onNode(tappable("美元")).performClick()
        rule.waitForIdle()

        rule.onNode(hasText("折合人民币不到 0.01 元，无法记账")).assertExists()
        rule.onNode(tappable("保存")).assertIsNotEnabled()
        assertEquals(0, runBlocking { db.entryDao().count() })
    }

    @Test
    fun `home opens a month that already holds a zero-cent record`() {
        runBlocking {
            EntryRepository(db, clock = { UiFixture.now }).add(
                ValidEntry(EntryType.EXPENSE, 0, Currency.USD, 1, 400_000, db.category("三餐").id, UiFixture.now, "", emptySet()),
            )
        }
        rule.setContent { TallyApp(UiFixture.container(db)) }

        rule.waitForNode(hasText("-0.00"))
        rule.onNode(summaryCell("支出", "0.00")).assertExists()
    }
}
