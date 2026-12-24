package app.tally.core.notify

import app.tally.core.category.CategoryNode
import app.tally.core.category.DefaultNodes
import app.tally.core.category.DefaultNodes.named
import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.entry.EntryType.INCOME
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyDecisionTest {

    /** 2026-12-08 12:00 Asia/Shanghai */
    private val t = 1_796_702_400_000L

    private fun entry(at: Long = t, cents: Long = 1250, type: EntryType = EXPENSE, auto: Boolean = false) =
        RecordedEntry(type, cents, at, auto)

    private fun recorded(vararg entries: RecordedEntry) =
        PossibleDuplicate.isRecorded(EXPENSE, 1250, t, entries.toList())

    // M32-05
    @Test
    fun `same type and amount within five minutes inclusive counts`() {
        assertTrue(recorded(entry(t)))
        assertTrue(recorded(entry(t - 300_000)))
        assertTrue(recorded(entry(t + 300_000)))
        assertEquals(false, recorded(entry(t - 300_001)))
        assertEquals(false, recorded(entry(t + 300_001)))
        assertEquals(false, recorded(entry(cents = 1249)))
        assertEquals(false, recorded(entry(cents = 1251)))
        assertEquals(false, recorded(entry(type = INCOME)))
        assertEquals(false, recorded())
    }

    // M32-05：通知记进去的账互相不算重复；手动的外币账按折合人民币算（R7）
    @Test
    fun `entries from notifications never count, any other entry does`() {
        assertEquals(false, recorded(entry(auto = true)))
        assertTrue(recorded(entry(auto = true), entry(auto = false)))
        // 美元账：折合人民币 1250 分
        assertTrue(recorded(RecordedEntry(EXPENSE, cnyCents = 1250, occurredAt = t + 1000, fromNotification = false)))
    }

    // M32-06
    @Test
    fun `adding entries never hides a duplicate and shifting time changes nothing`() = runBlocking<Unit> {
        val entries = arbitrary {
            RecordedEntry(
                Arb.element(EXPENSE, INCOME).bind(),
                Arb.element(1249L, 1250L).bind(),
                t + Arb.long(-700_000L..700_000L).bind(),
                Arb.boolean().bind(),
            )
        }
        checkAll(1000, Arb.list(entries, 0..6), entries, Arb.long(-10_000_000_000L..10_000_000_000L)) { list, extra, shift ->
            val before = PossibleDuplicate.isRecorded(EXPENSE, 1250, t, list)
            if (before) {
                assertTrue(PossibleDuplicate.isRecorded(EXPENSE, 1250, t, list + extra))
                assertTrue(PossibleDuplicate.isRecorded(EXPENSE, 1250, t, listOf(extra) + list))
            }
            val moved = list.map { it.copy(occurredAt = it.occurredAt + shift) }
            assertEquals(before, PossibleDuplicate.isRecorded(EXPENSE, 1250, t + shift, moved))
            // 整个列表的结果等于逐笔判断的“或”
            assertEquals(list.any { PossibleDuplicate.isRecorded(EXPENSE, 1250, t, listOf(it)) }, before)
        }
    }

    private val tree = DefaultNodes.build()
    private val expenseOther = tree.single { it.name == "其他" && it.type == EXPENSE && it.parentId == null }.id
    private val incomeOther = tree.single { it.name == "其他" && it.type == INCOME && it.parentId == null }.id
    private val daily = tree.named("日用品").id

    // M32-07
    @Test
    fun `a remembered category is used only for the exact merchant and type`() {
        val memory = listOf(MerchantMemory("虚构超市", EXPENSE, daily))
        fun guess(type: EntryType, merchant: String) = CategoryGuess.guess(type, merchant, memory, tree)
        assertEquals(daily, guess(EXPENSE, "虚构超市"))
        assertEquals(incomeOther, guess(INCOME, "虚构超市"))
        assertEquals(expenseOther, guess(EXPENSE, "虚构超市2"))
        assertEquals(expenseOther, guess(EXPENSE, "虚构"))
    }

    // M32-07
    @Test
    fun `an empty merchant has no memory and a hidden memory is still used`() {
        val shopping = tree.named("购物").id
        assertEquals(
            expenseOther,
            CategoryGuess.guess(EXPENSE, "", listOf(MerchantMemory("", EXPENSE, shopping)), tree),
        )
        val hidden = tree.map { if (it.id == daily || it.id == shopping) it.copy(hidden = true) else it }
        assertEquals(daily, CategoryGuess.guess(EXPENSE, "虚构超市", listOf(MerchantMemory("虚构超市", EXPENSE, daily)), hidden))
    }

    // 记着的分类不在了或类型不对（正常不会发生），退回默认分类
    @Test
    fun `a memory pointing at a missing or wrong-type category falls back`() {
        for (bad in listOf(9_999L, incomeOther)) {
            assertEquals(
                expenseOther,
                CategoryGuess.guess(EXPENSE, "虚构超市", listOf(MerchantMemory("虚构超市", EXPENSE, bad)), tree),
            )
        }
    }

    private fun fallback(categories: List<CategoryNode>, type: EntryType = EXPENSE) =
        CategoryGuess.guess(type, "", emptyList(), categories)

    // M32-08
    @Test
    fun `the fallback is the top-level other of that type`() {
        assertEquals(expenseOther, fallback(tree.reversed()))
        assertEquals(incomeOther, fallback(tree.reversed(), INCOME))
    }

    // M32-08
    @Test
    fun `without a visible other the last visible top-level by sort order is used`() {
        fun top(name: String) = tree.named(name).id
        val finance = top("金融")
        val people = top("人情")
        val renamed = tree.map { if (it.id == expenseOther) it.copy(name = "杂项") else it }
        // 改名后“杂项”仍排在最后
        assertEquals(expenseOther, fallback(renamed.reversed()))
        val hidden = tree.map { if (it.id == expenseOther) it.copy(hidden = true) else it }
        assertEquals(finance, fallback(hidden.reversed()))
        val removed = tree.filterNot { it.id == expenseOther || it.parentId == expenseOther }
        assertEquals(finance, fallback(removed.shuffled(kotlin.random.Random(7))))
        assertEquals(people, fallback(hidden.map { if (it.id == finance) it.copy(hidden = true) else it }))
        // 顺序看排序号，不看列表位置
        val foodLast = removed.map { if (it.id == top("餐饮")) it.copy(sortOrder = 99) else it }
        assertEquals(top("餐饮"), fallback(foodLast))
    }

    // M32-08
    @Test
    fun `a child named other is never chosen and nothing visible gives no guess`() {
        val onlyChildOther = listOf(
            CategoryNode(1, null, EXPENSE, "娱乐", 0),
            CategoryNode(2, 1, EXPENSE, "其他", 9),
        )
        assertEquals(1L, fallback(onlyChildOther))
        assertNull(fallback(onlyChildOther.map { it.copy(hidden = true) }))
        assertNull(fallback(onlyChildOther, INCOME))
        assertNull(fallback(emptyList()))
    }

    // M32-09
    @Test
    fun `only a trusted non-duplicate expense with a merchant is entered automatically`() {
        var rows = 0
        for (type in EntryType.entries) {
            for (merchant in listOf("", "虚构超市")) {
                for (trusted in listOf(true, false)) {
                    for (duplicate in listOf(true, false)) {
                        val expected =
                            if (type == EXPENSE && merchant == "虚构超市" && trusted && !duplicate) Handling.AUTO_ENTER
                            else Handling.PENDING
                        assertEquals(
                            "$type '$merchant' trusted=$trusted duplicate=$duplicate",
                            expected,
                            PaymentHandling.decide(type, merchant, trusted, duplicate),
                        )
                        rows++
                    }
                }
            }
        }
        assertEquals(16, rows)
    }
}
