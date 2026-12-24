package app.tally.core.category

import app.tally.core.entry.EntryType
import app.tally.core.entry.EntryType.EXPENSE
import app.tally.core.entry.EntryType.INCOME
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 默认图标和内置可选图标（PRD F3-7、F4-1）。 */
class CategoryIconsTest {
    private val tag = "🏷️"

    private fun node(id: Long, parentId: Long?, name: String, type: EntryType = EXPENSE, icon: String = "") =
        CategoryNode(id, parentId, type, name, id.toInt(), false, icon)

    private fun icons(vararg nodes: CategoryNode): Map<Long, String> = CategoryIcons.fill(nodes.toList()).associate { it.id to it.icon }

    /** 全部默认分类做成节点（id 从 1 连续）。 */
    private fun defaultNodes(): List<CategoryNode> = buildList {
        var id = 1L
        for (type in EntryType.entries) {
            for (parent in DefaultCategories.of(type)) {
                val parentId = id++
                add(node(parentId, null, parent.name, type))
                for (child in parent.children) add(node(id++, parentId, child, type))
            }
        }
    }

    /** 设计稿上的图标（零食水果用手机认得的 🥤）加上其余默认分类定下来的图标：以后不许悄悄变。 */
    private val frozenExpense = listOf(
        "餐饮=🍜: 三餐=🍜 买菜做饭=🥬 零食水果=🥤",
        "居住=🏠: 房贷=🏦 物业费=🏠 水费=💧 电费=💡 燃气费=🔥 维修装修=🔧",
        "交通=🚗: 车贷=🚘 充电=⚡ 停车过路=🅿️ 车险=🛡️ 保养维修=🛠️ 公共交通=🚌 打车=🚕",
        "购物=🛍️: 日用品=🧻 服饰鞋包=👕 美妆个护=💄 数码电器=💻 家居家纺=🛋️",
        "通讯订阅=📱: 话费=📞 宽带=🌐 会员订阅=🎫",
        "医疗健康=💊: 看病=🏥 药品=💊 体检=🩺 运动健身=🏃",
        "学习=📚: 书籍=📖 课程=🎓 考试认证=📝",
        "娱乐=🎮: 电影演出=🎬 游戏=🎮 旅行出游=✈️ 其他娱乐=🎲",
        "人情=🧧: 孝敬长辈=👵 红包礼金=🧧 请客聚餐=🍻 送礼=🎁",
        "金融=💰: 人身保险=☔ 手续费=🧾 利息=💹 投资亏损=📉",
        "其他=📦: 其他=📦",
    )
    private val frozenIncome = "工资=💼 年终奖=🏆 副业=🧰 投资理财=📈 其他=📦"

    // M2-01
    @Test
    fun `every default category gets its frozen icon`() {
        val filled = CategoryIcons.fill(defaultNodes())
        val byId = filled.associateBy { it.id }
        fun text(n: CategoryNode) = "${n.name}=${n.icon}"
        val expense = filled.filter { it.type == EXPENSE && it.parentId == null }.map { p ->
            text(p) + ": " + filled.filter { it.parentId == p.id }.joinToString(" ") { text(it) }
        }
        assertEquals(frozenExpense, expense)
        assertEquals(frozenIncome, filled.filter { it.type == INCOME }.joinToString(" ") { text(it) })
        assertEquals(defaultNodes().size, byId.size)
        // M51-I1：改名是换名字，默认图标表不多不少。
        assertEquals(60, CategoryIcons.defaults.size)
    }

    // M2-02
    @Test
    fun `every default is in the picker, none is the fallback and the expense parents differ`() {
        val filled = CategoryIcons.fill(defaultNodes())
        assertEquals(60, filled.size)
        for (c in filled) {
            assertTrue("${c.name} blank", c.icon.isNotBlank())
            assertTrue("${c.name} ${c.icon} not in picker", c.icon in CategoryIcons.picker)
            assertNotEquals(c.name, tag, c.icon)
        }
        assertEquals(11, filled.filter { it.type == EXPENSE && it.parentId == null }.map { it.icon }.toSet().size)
        // 建库时按 (类型, 上级名, 名字) 查到的和整批配的一样。
        val byId = filled.associateBy { it.id }
        for (c in filled) assertEquals(c.name, c.icon, CategoryIcons.defaultIcon(c.type, c.parentId?.let { byId.getValue(it).name }, c.name))
    }

    // M2-03：安卓 10 的手机只认得 Emoji 12.0 及以前的表情。
    @Test
    fun `no picker icon needs Emoji 13 or newer`() {
        val newer = listOf(
            0x1F6D6..0x1F6D7, 0x1F6DC..0x1F6DF, 0x1F6FB..0x1F6FC, 0x1F7F0..0x1F7F0, 0x1F90C..0x1F90C, 0x1F972..0x1F972,
            0x1F977..0x1F979, 0x1F9A3..0x1F9A4, 0x1F9AB..0x1F9AD, 0x1F9CB..0x1F9CC, 0x1FA74..0x1FA77, 0x1FA7B..0x1FA7F,
            0x1FA83..0x1FA8F, 0x1FA96..0x1FAFF,
        )
        assertTrue("picker too small: ${CategoryIcons.picker.size}", CategoryIcons.picker.size >= 60)
        assertTrue(tag in CategoryIcons.picker)
        assertEquals(CategoryIcons.picker.size, CategoryIcons.picker.toSet().size)
        for (icon in CategoryIcons.picker) {
            assertTrue("blank", icon.isNotBlank())
            assertTrue(icon, icon.length <= CategoryIcons.MAX_LENGTH)
            icon.codePoints().forEach { cp ->
                assertFalse("$icon joined sequence", cp == 0x200D)
                assertFalse("$icon U+${cp.toString(16)}", newer.any { cp in it })
            }
        }
    }

    // M2-04
    @Test
    fun `a name that is unique among the defaults keeps its icon wherever it is`() {
        val r = icons(node(1, null, "宠物"), node(2, 1, "房贷"), node(3, null, "房贷"))
        assertEquals("🏦", r[2])
        assertEquals("🏦", r[3])
    }

    // M2-05
    @Test
    fun `an ambiguous name falls back to the parent icon`() {
        assertEquals("🍜", icons(node(1, null, "餐饮"), node(2, 1, "其他"))[2])
    }

    // M2-06
    @Test
    fun `the type is part of the match`() {
        assertEquals(tag, icons(node(1, null, "房贷", INCOME))[1])
        assertEquals(tag, icons(node(1, null, "工资", EXPENSE))[1])
        val r = icons(node(1, null, "其他", INCOME), node(2, null, "其他", EXPENSE))
        assertEquals("📦", r[1])
        assertEquals("📦", r[2])
        assertEquals("💼", icons(node(1, null, "工资", INCOME))[1])
    }

    // M2-07
    @Test
    fun `custom categories get the fallback, custom children their parent's icon`() {
        val r = icons(node(1, null, "宠物"), node(2, 1, "猫粮"), node(3, null, "餐饮"), node(4, 3, "咖啡"))
        assertEquals(listOf(tag, tag, "🍜", "🍜"), listOf(r[1], r[2], r[3], r[4]))
    }

    // M2-08
    @Test
    fun `children of a renamed default parent are still matched by their own name`() {
        val r = icons(node(1, null, "吃喝"), node(2, 1, "三餐"), node(3, 1, "夜宵"))
        assertEquals(listOf(tag, "🍜", tag), listOf(r[1], r[2], r[3]))
    }

    // M2-09
    @Test
    fun `parents are resolved before children whatever the order`() {
        val r = icons(node(1, 9, "自定义"), node(9, null, "房贷"))
        assertEquals("🏦", r[9])
        assertEquals("🏦", r[1])
    }

    // M2-10
    @Test
    fun `only blank icons are filled`() {
        val r = icons(
            node(1, null, "餐饮", icon = "🚀"),
            node(2, 1, "三餐", icon = ""),
            node(3, 1, "自定义", icon = "  "),
            node(4, null, "自建", icon = "☕"),
        )
        assertEquals(mapOf(1L to "🚀", 2L to "🍜", 3L to "🚀", 4L to "☕"), r)
    }

    // M2-11
    @Test
    fun `filling is total, order independent, idempotent and touches nothing else`(): Unit = runBlocking {
        // M51-I6：改名前的两个名字也在池子里。
        val names = defaultNodes().map { it.name }.distinct() + listOf("零食饮料水果", "旅行住宿门票", "宠物", "it's", "🚀", "夜宵", "")
        checkAll(PropTestConfig(iterations = 300), Arb.long()) { seed ->
            val r = Random(seed)
            var id = 0L
            val tree = buildList {
                repeat(r.nextInt(1, 6)) {
                    val type = EntryType.entries.random(r)
                    val parent = node(++id, null, names.random(r), type).copy(hidden = r.nextBoolean())
                    add(parent)
                    repeat(r.nextInt(0, 5)) { add(node(++id, parent.id, names.random(r), type).copy(hidden = r.nextBoolean())) }
                }
            }.shuffled(r)

            val filled = CategoryIcons.fill(tree)
            assertEquals(tree, filled.map { it.copy(icon = "") })
            for (c in filled) assertTrue("${c.name} <${c.icon}>", c.icon in CategoryIcons.picker)
            val shuffled = CategoryIcons.fill(tree.shuffled(r))
            assertEquals(filled.associate { it.id to it.icon }, shuffled.associate { it.id to it.icon })
            assertEquals(filled, CategoryIcons.fill(filled))
        }
    }

    // M51-I2：旧备份里改名前的两个子分类还配原来的图标。
    @Test
    fun `the old names still get their icons under their old parents`() {
        val r = icons(node(1, null, "餐饮"), node(2, 1, "零食饮料水果"), node(3, null, "娱乐"), node(4, 3, "旅行住宿门票"))
        assertEquals("🥤", r[2])
        assertEquals("✈️", r[4])
    }

    // M51-I3
    @Test
    fun `the old names keep their icons under a custom parent and as top level`() {
        val r = icons(
            node(1, null, "宠物"), node(2, 1, "零食饮料水果"), node(3, 1, "旅行住宿门票"),
            node(4, null, "零食饮料水果"), node(5, null, "旅行住宿门票"),
        )
        assertEquals(listOf("🥤", "✈️", "🥤", "✈️"), listOf(r[2], r[3], r[4], r[5]))
    }

    // M51-I4
    @Test
    fun `the old names are no longer defaults`() {
        assertEquals(null, CategoryIcons.defaultIcon(EXPENSE, "餐饮", "零食饮料水果"))
        assertEquals(null, CategoryIcons.defaultIcon(EXPENSE, "娱乐", "旅行住宿门票"))
        assertEquals(emptyList<DefaultIcon>(), CategoryIcons.defaults.filter { it.name == "零食饮料水果" || it.name == "旅行住宿门票" })
        assertEquals("🥤", CategoryIcons.defaultIcon(EXPENSE, "餐饮", "零食水果"))
        assertEquals("✈️", CategoryIcons.defaultIcon(EXPENSE, "娱乐", "旅行出游"))
    }

    // M51-I5
    @Test
    fun `an old name does not match income and does not replace a chosen icon`() {
        assertEquals(tag, icons(node(1, null, "零食饮料水果", INCOME))[1])
        assertEquals("☕", icons(node(1, null, "餐饮"), node(2, 1, "零食饮料水果", icon = "☕"))[2])
    }

    // M51-I7：把树里的旧名换成新名，配出来的图标一个都不变。
    @Test
    fun `old and new names resolve to the same icons in any tree`(): Unit = runBlocking {
        val renames = mapOf("零食饮料水果" to "零食水果", "旅行住宿门票" to "旅行出游")
        val four = renames.keys.toList() + renames.values
        val others = listOf("餐饮", "娱乐", "三餐", "宠物", "")
        checkAll(PropTestConfig(iterations = 300), Arb.long()) { seed ->
            val r = Random(seed)
            fun name() = if (r.nextInt(3) > 0) four.random(r) else others.random(r)
            var id = 0L
            val tree = buildList {
                repeat(r.nextInt(1, 6)) {
                    val type = EntryType.entries.random(r)
                    val parent = node(++id, null, name(), type)
                    add(parent)
                    repeat(r.nextInt(0, 5)) { add(node(++id, parent.id, name(), type)) }
                }
            }
            val renamed = tree.map { it.copy(name = renames[it.name] ?: it.name) }
            assertEquals(
                "seed $seed",
                CategoryIcons.fill(tree).associate { it.id to it.icon },
                CategoryIcons.fill(renamed).associate { it.id to it.icon },
            )
        }
    }
}
