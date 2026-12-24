package app.tally.core.category

import app.tally.core.entry.EntryType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 默认分类必须和 PRD 6.2 / 6.3 一字不差，并且满足分类树的规则。 */
class DefaultCategoriesTest {

    // W3-01
    @Test
    fun `expense defaults match PRD 6_2 exactly and in order`() {
        val expected = listOf(
            "餐饮" to listOf("三餐", "买菜做饭", "零食水果"),
            "居住" to listOf("房贷", "物业费", "水费", "电费", "燃气费", "维修装修"),
            "交通" to listOf("车贷", "充电", "停车过路", "车险", "保养维修", "公共交通", "打车"),
            "购物" to listOf("日用品", "服饰鞋包", "美妆个护", "数码电器", "家居家纺"),
            "通讯订阅" to listOf("话费", "宽带", "会员订阅"),
            "医疗健康" to listOf("看病", "药品", "体检", "运动健身"),
            "学习" to listOf("书籍", "课程", "考试认证"),
            "娱乐" to listOf("电影演出", "游戏", "旅行出游", "其他娱乐"),
            "人情" to listOf("孝敬长辈", "红包礼金", "请客聚餐", "送礼"),
            "金融" to listOf("人身保险", "手续费", "利息", "投资亏损"),
            "其他" to listOf("其他"),
        )
        assertEquals(expected, DefaultCategories.expense.map { it.name to it.children })
        assertEquals(DefaultCategories.expense, DefaultCategories.of(EntryType.EXPENSE))
    }

    // W3-01
    @Test
    fun `income defaults match PRD 6_3 exactly and in order`() {
        assertEquals(
            listOf("工资", "年终奖", "副业", "投资理财", "其他"),
            DefaultCategories.income.map { it.name },
        )
        assertEquals(DefaultCategories.income, DefaultCategories.of(EntryType.INCOME))
    }

    // W3-02: exhaustive over the whole (finite) default table.
    // The WI-7 CategoryRules.validateName link is added when that rule exists; the Law conditions are checked here directly.
    @Test
    fun `default tree satisfies the category invariants`() {
        val expense = DefaultCategories.expense
        val income = DefaultCategories.income
        assertEquals(11, expense.size)
        assertEquals(44, expense.sumOf { it.children.size })
        assertEquals(5, income.size)
        assertTrue("income parents must have no children", income.all { it.children.isEmpty() })
        // M51-A2：改名前的两个名字哪儿都不能再出现。
        val all = (expense + income).flatMap { listOf(it.name) + it.children }
        assertEquals(emptyList<String>(), all.filter { it == "零食饮料水果" || it == "旅行住宿门票" })

        val problems = mutableListOf<String>()
        fun checkSiblings(where: String, names: List<String>) {
            if (names.toSet().size != names.size) problems += "duplicate sibling under $where: $names"
            names.forEach { n ->
                if (n.isBlank()) problems += "blank name under $where"
                if (n != n.trim()) problems += "untrimmed name '$n' under $where"
                if (n.codePointCount(0, n.length) > 20) problems += "name over 20 code points '$n' under $where"
            }
        }
        for (type in EntryType.entries) {
            val parents = DefaultCategories.of(type)
            checkSiblings("$type root", parents.map { it.name })
            parents.forEach { p -> checkSiblings("$type/${p.name}", p.children) }
        }
        assertEquals(emptyList<String>(), problems)

        // W3-02 / WI-7 link: every default name passes CategoryRules.validateName as it stands (renaming to itself is accepted),
        // and re-adding any default name next to itself is refused as a duplicate.
        val nodes = DefaultNodes.build()
        val rejected = nodes.filter {
            CategoryRules.validateName(it.name, it.type, it.parentId, nodes, selfId = it.id) != CategoryNameResult.Ok(it.name)
        }
        assertEquals(emptyList<CategoryNode>(), rejected)
        val notDuplicate = nodes.filter {
            CategoryRules.validateName(it.name, it.type, it.parentId, nodes) != CategoryNameResult.Duplicate
        }
        assertEquals(emptyList<CategoryNode>(), notDuplicate)
    }
}
