package app.tally.core.category

import app.tally.core.category.DefaultNodes.named
import app.tally.core.entry.EntryType
import app.tally.core.stats.CategoryBreakdown
import app.tally.core.stats.FDec
import app.tally.core.stats.Gen
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 分类规则：能不能删、名字是否合格、排序、记账时能选哪些、隐藏不影响统计。 */
class CategoryRulesTest {
    private val x = EntryType.EXPENSE
    private val inc = EntryType.INCOME
    private val defaults = DefaultNodes.build()
    private fun ok(s: String) = CategoryNameResult.Ok(s)
    private val inUse = DeleteCheck.Refused(RefuseReason.InUse)

    // W7-01
    @Test
    fun `only a category with no entries on itself or its children can be deleted`() {
        assertEquals(DeleteCheck.Allowed, CategoryRules.canDelete(0))
        assertEquals(inUse, CategoryRules.canDelete(1))
        assertEquals(DeleteCheck.Allowed, CategoryRules.canDelete(0, listOf(0, 0, 0)))
        assertEquals(inUse, CategoryRules.canDelete(0, listOf(0, 1, 0)))
        assertEquals(inUse, CategoryRules.canDelete(2, listOf(0, 0)))
    }

    // W7-02
    @Test
    fun `name rules - trimmed, not blank, at most 20 characters, unique among same-type siblings`() {
        val canyin = defaults.named("餐饮").id
        val jiaotong = defaults.named("交通").id
        fun under(parent: Long?, raw: String, type: EntryType = x, self: Long? = null) =
            CategoryRules.validateName(raw, type, parent, defaults, self)

        assertEquals(ok("外卖"), under(canyin, "外卖"))
        assertEquals(ok("外卖"), under(canyin, " 外卖 "))
        assertEquals(CategoryNameResult.Blank, under(canyin, ""))
        assertEquals(CategoryNameResult.Blank, under(canyin, "  "))
        assertEquals(CategoryNameResult.Blank, under(canyin, "　"))
        val twenty = "饭".repeat(20)
        assertEquals(ok(twenty), under(canyin, twenty))
        assertEquals(CategoryNameResult.TooLong, under(canyin, "饭".repeat(21)))
        val noodles = "🍜".repeat(20) // 40 UTF-16 units, 20 characters
        assertEquals(ok(noodles), under(canyin, noodles))
        assertEquals(CategoryNameResult.TooLong, under(canyin, "🍜".repeat(21)))
        assertEquals(CategoryNameResult.Duplicate, under(canyin, "三餐"))
        assertEquals(CategoryNameResult.Duplicate, under(canyin, " 三餐 "))
        assertEquals(ok("三餐"), under(jiaotong, "三餐"))
        val sancan = defaults.named("三餐")
        assertEquals(ok("三餐"), under(canyin, "三餐", self = sancan.id))
        assertEquals(CategoryNameResult.Duplicate, under(canyin, "买菜做饭", self = sancan.id))
        // 一级分类：只和同类型的一级分类比
        assertEquals(ok("工资"), under(null, "工资", x))
        assertEquals(CategoryNameResult.Duplicate, under(null, "工资", inc))
        assertEquals(CategoryNameResult.Duplicate, under(null, "餐饮", x))
        assertEquals(ok("餐饮"), under(null, "餐饮", inc))
        // 二级分类的名字可以和一级分类同名（“其他/其他”）
        assertEquals(ok("交通"), under(canyin, "交通"))
    }

    private sealed interface Op {
        data class Add(val raw: String) : Op
        data class Rename(val index: Int, val raw: String) : Op
    }

    // W7-03
    @Test
    fun `applying only accepted adds and renames keeps sibling names unique`(): Unit = runBlocking {
        val pieces = listOf("饭", "面", "粥", " ", "　", "\t")
        val raw = Arb.list(Arb.element(pieces), 0..4).map { it.joinToString("") }
        val op = Arb.bind(Arb.boolean(), Arb.int(0..20), raw) { add, i, r -> if (add) Op.Add(r) else Op.Rename(i, r) }
        checkAll(Arb.list(op, 0..30)) { ops ->
            var all = defaults
            val parent = all.named("餐饮").id
            var next = all.maxOf { it.id } + 1
            for (o in ops) {
                val siblings = all.filter { it.parentId == parent }
                when (o) {
                    is Op.Add -> {
                        val r = CategoryRules.validateName(o.raw, x, parent, all)
                        if (r is CategoryNameResult.Ok) all = all + CategoryNode(next++, parent, x, r.name, siblings.size)
                    }
                    is Op.Rename -> {
                        val target = siblings[o.index % siblings.size]
                        val r = CategoryRules.validateName(o.raw, x, parent, all, target.id)
                        if (r is CategoryNameResult.Ok) all = all.map { if (it.id == target.id) it.copy(name = r.name) else it }
                    }
                }
                val names = all.filter { it.parentId == parent }.map { it.name }
                assertEquals("duplicate after $o: $names", names.size, names.toSet().size)
                assertTrue(names.none { it.isBlank() || it != it.trim() })
            }
        }
    }

    // W7-04
    @Test
    fun `reorder moves one item and renumbers sortOrder 0 to n-1`(): Unit = runBlocking {
        val arb = Arb.int(1..30).map { n -> (1..n).map { CategoryNode(it * 10L, null, x, "c$it", it * 3) } }
        checkAll(arb, Arb.int(0..29), Arb.int(0..29)) { list, f, t ->
            val from = f % list.size
            val to = t % list.size
            val result = CategoryRules.reorder(list, from, to)
            assertEquals(list.map { it.id }.sorted(), result.map { it.id }.sorted())
            assertEquals(list[from].id, result[to].id)
            val others = list.filterIndexed { i, _ -> i != from }.map { it.id }
            assertEquals(others, result.map { it.id }.filter { it != list[from].id })
            assertEquals((0 until list.size).toList(), result.map { it.sortOrder })
            assertEquals(list.map { it.name }.sorted(), result.map { it.name }.sorted())
        }
        val three = defaults.filter { it.parentId == defaults.named("餐饮").id }
        assertEquals(listOf("零食水果", "三餐", "买菜做饭"), CategoryRules.reorder(three, 2, 0).map { it.name })
        assertEquals(listOf("买菜做饭", "三餐", "零食水果"), CategoryRules.reorder(three, 0, 1).map { it.name })
        assertThrows(IllegalArgumentException::class.java) { CategoryRules.reorder(three, 3, 0) }
        assertThrows(IllegalArgumentException::class.java) { CategoryRules.reorder(three, 0, -1) }
    }

    // W7-05
    @Test
    fun `hidden categories and children of hidden parents are not offered when recording`() {
        val hideFun = CategoryRules.setHidden(defaults, defaults.named("娱乐").id, true)
        val picker = CategoryRules.pickerList(hideFun, x).map { it.name }
        for (gone in listOf("娱乐", "电影演出", "游戏", "旅行出游", "其他娱乐")) assertFalse(gone, gone in picker)
        assertEquals(55 - 5, picker.size)
        assertEquals(listOf("餐饮", "三餐", "买菜做饭", "零食水果", "居住"), picker.take(5))

        val hideMeals = CategoryRules.setHidden(defaults, defaults.named("三餐").id, true)
        val picker2 = CategoryRules.pickerList(hideMeals, x).map { it.name }
        assertEquals(listOf("餐饮", "买菜做饭", "零食水果", "居住"), picker2.take(4))

        assertEquals(listOf("工资", "年终奖", "副业", "投资理财", "其他"), CategoryRules.pickerList(hideFun, inc).map { it.name })
        assertEquals(defaults.filter { it.type == x }.map { it.id }, CategoryRules.pickerList(defaults, x).map { it.id })
    }

    /** 随机分类树：每种类型 0..6 个一级，每个一级 0..4 个二级；隐藏和排序号随机。 */
    private val tree = Arb.bind(
        Arb.list(Arb.int(0..4), 0..6),
        Arb.list(Arb.int(0..4), 0..6),
        Arb.list(Arb.boolean(), 70..70),
        Arb.list(Arb.int(0..9), 70..70),
    ) { exp, inc_, hidden, orders ->
        val out = mutableListOf<CategoryNode>()
        var next = 1L
        for ((type, kids) in listOf(x to exp, inc to inc_)) {
            for (k in kids) {
                val pid = next++
                out += CategoryNode(pid, null, type, "p$pid", orders[(pid % 70).toInt()], hidden[(pid % 70).toInt()])
                repeat(k) {
                    val cid = next++
                    out += CategoryNode(cid, pid, type, "c$cid", orders[(cid % 70).toInt()], hidden[(cid % 70).toInt()])
                }
            }
        }
        out.toList()
    }

    // W7-06
    @Test
    fun `picker list never offers hidden categories, offers every other one, parents then their children in order`(): Unit = runBlocking {
        checkAll(tree, Arb.element(EntryType.entries)) { all, type ->
            val byId = all.associateBy { it.id }
            val picker = CategoryRules.pickerList(all, type)
            val offered = picker.map { it.id }.toSet()
            assertEquals("no duplicates", picker.size, offered.size)
            for (c in picker) {
                assertEquals(type, c.type)
                assertFalse("hidden offered: $c", c.hidden)
                c.parentId?.let { assertFalse("child of hidden parent offered: $c", byId.getValue(it).hidden) }
            }
            val expected = all.filter { it.type == type && !it.hidden && (it.parentId == null || !byId.getValue(it.parentId).hidden) }
            assertEquals(expected.map { it.id }.toSet(), offered)
            // order: each parent (by sortOrder, id) followed by its own children (by sortOrder, id)
            val parents = picker.filter { it.parentId == null }
            assertEquals(parents.sortedWith(compareBy({ it.sortOrder }, { it.id })), parents)
            var currentParent: Long? = null
            for (c in picker) {
                if (c.parentId == null) currentParent = c.id else assertEquals("child out of place: $c", currentParent, c.parentId)
            }
            for (p in parents) {
                val kids = picker.filter { it.parentId == p.id }
                assertEquals(kids.sortedWith(compareBy({ it.sortOrder }, { it.id })), kids)
            }
        }
    }

    // W7-07
    @Test
    fun `hide then unhide restores the picker, and hiding never changes the stats`(): Unit = runBlocking {
        val ids = FDec.categories.map { it.id }
        checkAll(Arb.element(defaults.map { it.id }), Gen.entries(ids, size = 0..60)) { id, entries ->
            val hidden = CategoryRules.setHidden(defaults, id, true)
            assertTrue(hidden.single { it.id == id }.hidden)
            assertFalse(id in CategoryRules.pickerList(hidden, defaults.single { it.id == id }.type).map { it.id })
            val back = CategoryRules.setHidden(hidden, id, false)
            assertEquals(defaults, back)
            for (t in EntryType.entries) assertEquals(CategoryRules.pickerList(defaults, t), CategoryRules.pickerList(back, t))
            assertEquals(
                CategoryBreakdown.of(entries, defaults.map { it.toStat() }, FDec.DEC, FDec.SHANGHAI),
                CategoryBreakdown.of(entries, hidden.map { it.toStat() }, FDec.DEC, FDec.SHANGHAI),
            )
        }
        // the default nodes carry the same stats view as the F-DEC fixture
        assertEquals(FDec.categories, defaults.map { it.toStat() })
        assertEquals(
            CategoryBreakdown.of(FDec.entries, FDec.categories, FDec.DEC, FDec.SHANGHAI),
            CategoryBreakdown.of(FDec.entries, CategoryRules.setHidden(defaults, defaults.named("娱乐").id, true).map { it.toStat() }, FDec.DEC, FDec.SHANGHAI),
        )
    }
}
