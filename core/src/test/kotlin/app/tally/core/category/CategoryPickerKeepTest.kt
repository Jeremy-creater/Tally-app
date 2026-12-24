package app.tally.core.category

import app.tally.core.category.DefaultNodes.named
import app.tally.core.entry.EntryType
import org.junit.Assert.assertEquals
import org.junit.Test

/** 改旧的周期账时：隐藏的分类仍不能选，但它原来用的那个（和上级）保留。 */
class CategoryPickerKeepTest {
    private val x = EntryType.EXPENSE
    private val defaults = DefaultNodes.build()

    private fun hide(vararg names: String): List<CategoryNode> =
        names.fold(defaults) { all, name -> CategoryRules.setHidden(all, all.named(name).id, true) }

    private fun names(all: List<CategoryNode>, keep: String?): List<String> =
        CategoryRules.pickerList(all, x, keep?.let { all.named(it).id }).map { it.name }

    @Test
    fun `the kept category stays although hidden, other hidden ones do not`() {
        val all = hide("车贷", "充电")
        val without = names(all, null)
        val kept = names(all, "车贷")
        assertEquals(without.size + 1, kept.size)
        assertEquals(listOf("交通", "车贷", "停车过路"), kept.subList(kept.indexOf("交通"), kept.indexOf("交通") + 3))
    }

    @Test
    fun `a kept child of a hidden parent brings the parent but not its siblings`() {
        val all = hide("娱乐")
        val kept = names(all, "游戏")
        assertEquals(names(all, null).size + 2, kept.size)
        assertEquals(listOf("娱乐", "游戏", "人情"), kept.subList(kept.indexOf("娱乐"), kept.indexOf("娱乐") + 3))
    }

    @Test
    fun `keeping a visible category or one of another type changes nothing`() {
        val all = hide("车贷")
        assertEquals(names(all, null), names(all, "打车"))
        val wage = all.named("工资", EntryType.INCOME).id
        assertEquals(CategoryRules.pickerList(all, x), CategoryRules.pickerList(all, x, wage))
    }
}
