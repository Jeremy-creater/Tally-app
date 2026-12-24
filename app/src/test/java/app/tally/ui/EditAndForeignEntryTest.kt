package app.tally.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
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

/** FX-7 守卫：外币记账能存对；改已存的外币账沿用当时汇率、不多出记录；改日期跨月后账挪到那个月。 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class EditAndForeignEntryTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val db = inMemoryDb()

    @After
    fun close() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        runBlocking { db.withTransaction { } }
        db.close()
    }

    private val row = hasText("餐饮·三餐")

    private fun all() = runBlocking { db.entryDao().getAll() }

    private fun open() {
        rule.setContent { TallyApp(UiFixture.container(db)) }
        rule.waitForNode(homeTab)
    }

    /** US$10.50，记账时汇率 7.0（73.50 元），2026-12-01 12:00。 */
    private fun seedUsd() = runBlocking {
        EntryRepository(db, clock = { UiFixture.at(2026, 12, 1, 12, 0) }).add(
            ValidEntry(EntryType.EXPENSE, 7350, Currency.USD, 1050, 7_000_000, db.category("三餐").id, UiFixture.at(2026, 12, 1, 12, 0), "", emptySet()),
        )
    }

    private fun openStored() {
        rule.waitForNode(summaryCell("支出", "73.50"))
        rule.onNode(hasScrollAction()).performScrollToNode(row)
        rule.onNode(row).performClick()
        rule.waitForNode(tappable("删除"))
    }

    @Test
    fun `a US dollar expense shows the converted amount and is stored with its rate`() {
        runBlocking { SettingsRepository(db).setRate(Currency.USD, 7_123_400) }
        open()
        rule.onNode(plusButton).performClick()
        rule.waitForNode(tappable("餐饮"))
        listOf("1", "0", ".", "5").forEach { rule.onNode(tappable(it)).performClick() }
        rule.onNode(tappable("餐饮")).performClick()
        rule.onNode(tappable("人民币")).performScrollTo().performClick()
        rule.waitForNode(tappable("美元"))
        rule.onNode(tappable("美元")).performClick()
        rule.waitForNode(hasText("折合人民币 74.80"))
        rule.onNode(tappable("保存")).performClick()

        rule.waitUntil(5_000) { all().size == 1 }
        rule.waitForNode(summaryCell("支出", "74.80"))
        val stored = all().single()
        assertEquals(Currency.USD, stored.currency)
        assertEquals(1050L, stored.originalCents)
        assertEquals(7_123_400L, stored.rateMicros)
        assertEquals(7480L, stored.cnyCents)
        assertEquals(runBlocking { db.category("餐饮") }.id, stored.categoryId)
    }

    @Test
    fun `editing the note of a foreign record keeps its old rate and adds no record`() {
        seedUsd()
        runBlocking { SettingsRepository(db).setRate(Currency.USD, 8_000_000) }
        val before = all().single()
        open()
        openStored()
        rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("机场")
        rule.onNode(tappable("保存")).performClick()

        rule.waitUntil(5_000) { all().single().note == "机场" }
        rule.waitForNode(summaryCell("支出", "73.50"))
        assertEquals(listOf(before.copy(note = "机场")), all())
    }

    @Test
    fun `changing the date to the previous month moves the record there`() {
        seedUsd()
        val before = all().single()
        open()
        openStored()
        rule.onNode(tappable("12月1日")).performScrollTo().performClick()
        rule.onNodeWithContentDescription("Change to previous month").performClick()
        val day = hasText("November 30, 2026", substring = true)
        rule.waitForNode(day)
        rule.onNode(day).performClick()
        rule.onNode(tappable("确定")).performClick()
        rule.waitForNode(tappable("11月30日"))
        rule.onNode(tappable("保存")).performClick()

        rule.waitUntil(5_000) { all().single().occurredAt != before.occurredAt }
        assertEquals(listOf(before.copy(occurredAt = UiFixture.at(2026, 11, 30, 12, 0))), all())
        rule.waitForNode(summaryCell("支出", "0.00"))
        rule.onNodeWithContentDescription("上一月").performClick()
        rule.waitForNode(hasText("2026年11月"))
        rule.waitForNode(summaryCell("支出", "73.50"))
    }
}
