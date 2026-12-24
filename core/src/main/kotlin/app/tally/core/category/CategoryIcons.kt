package app.tally.core.category

import app.tally.core.entry.EntryType

/** 默认图标表里的一行：[parent] 为空是一级分类。 */
data class DefaultIcon(val type: EntryType, val parent: String?, val name: String, val icon: String)

/**
 * 分类的表情图标（PRD F3-7、F4-1）。只用 Emoji 12.0 及以前的、不带连接符的表情：安卓 10 的手机认得。
 * 改默认表只影响以后新装和恢复旧备份；数据库升级脚本用自己冻结的一份。
 */
object CategoryIcons {
    /** 没有可配的图标时用的 🏷️（新建一级分类也用它）。 */
    const val FALLBACK = "🏷️"

    /** 备份里一个图标最多这么多个字符（UTF-16 单元）。 */
    const val MAX_LENGTH = 16

    val defaults: List<DefaultIcon> = buildList {
        fun expense(parent: String, icon: String, vararg children: Pair<String, String>) {
            add(DefaultIcon(EntryType.EXPENSE, null, parent, icon))
            for ((name, childIcon) in children) add(DefaultIcon(EntryType.EXPENSE, parent, name, childIcon))
        }
        fun income(name: String, icon: String) = add(DefaultIcon(EntryType.INCOME, null, name, icon))

        expense("餐饮", "🍜", "三餐" to "🍜", "买菜做饭" to "🥬", "零食水果" to "🥤")
        expense("居住", "🏠", "房贷" to "🏦", "物业费" to "🏠", "水费" to "💧", "电费" to "💡", "燃气费" to "🔥", "维修装修" to "🔧")
        expense(
            "交通", "🚗",
            "车贷" to "🚘", "充电" to "⚡", "停车过路" to "🅿️", "车险" to "🛡️", "保养维修" to "🛠️", "公共交通" to "🚌", "打车" to "🚕",
        )
        expense("购物", "🛍️", "日用品" to "🧻", "服饰鞋包" to "👕", "美妆个护" to "💄", "数码电器" to "💻", "家居家纺" to "🛋️")
        expense("通讯订阅", "📱", "话费" to "📞", "宽带" to "🌐", "会员订阅" to "🎫")
        expense("医疗健康", "💊", "看病" to "🏥", "药品" to "💊", "体检" to "🩺", "运动健身" to "🏃")
        expense("学习", "📚", "书籍" to "📖", "课程" to "🎓", "考试认证" to "📝")
        expense("娱乐", "🎮", "电影演出" to "🎬", "游戏" to "🎮", "旅行出游" to "✈️", "其他娱乐" to "🎲")
        expense("人情", "🧧", "孝敬长辈" to "👵", "红包礼金" to "🧧", "请客聚餐" to "🍻", "送礼" to "🎁")
        expense("金融", "💰", "人身保险" to "☔", "手续费" to "🧾", "利息" to "💹", "投资亏损" to "📉")
        expense("其他", "📦", "其他" to "📦")

        income("工资", "💼")
        income("年终奖", "🏆")
        income("副业", "🧰")
        income("投资理财", "📈")
        income("其他", "📦")
    }

    /** 改过名的默认分类原来的名字：不再新建，只用来给旧备份里图标空着的分类配图标。 */
    private val legacy: List<DefaultIcon> = listOf(
        DefaultIcon(EntryType.EXPENSE, "餐饮", "零食饮料水果", "🥤"),
        DefaultIcon(EntryType.EXPENSE, "娱乐", "旅行住宿门票", "✈️"),
    )

    /** 默认分类用不到、但换图标时能选的。 */
    private val extras = listOf(
        "🍚", "🍔", "🍕", "🍰", "🍎", "☕", "🍺", "🛒",
        "🚇", "🚲", "🚄", "⛽", "🏨", "🔑",
        "👶", "👔", "👟", "👜", "⌚", "👓", "💇", "🧴", "🧸", "🦷",
        "🎵", "🎤", "🎨", "📷", "⚽", "🏊", "🐶", "🐱", "🌷", "❤️", "💸", "🌟",
    )

    /** 内置可选的一组图标，换图标只能从这里选。 */
    val picker: List<String> = (defaults.map { it.icon } + extras + FALLBACK).distinct()

    /** (类型, 上级名, 名字) 正好是默认分类时它的图标。 */
    fun defaultIcon(type: EntryType, parent: String?, name: String): String? =
        defaults.firstOrNull { it.type == type && it.parent == parent && it.name == name }?.icon

    /**
     * 给图标空着的分类配上图标，别的字段和已有的图标都不动，顺序不变。依次试：
     * (类型, 上级名, 名字) 和默认分类完全一样；名字在同类型默认分类里只出现一次；
     * 否则二级跟它的一级，一级用 [FALLBACK]。先配一级再配二级。
     */
    fun fill(categories: List<CategoryNode>, table: List<DefaultIcon> = defaults + legacy): List<CategoryNode> {
        val exact = table.associate { Triple(it.type, it.parent, it.name) to it.icon }
        val unique = table.groupBy { it.type to it.name }.filterValues { it.size == 1 }.mapValues { it.value.single().icon }
        val byId = categories.associateBy { it.id }
        fun byName(c: CategoryNode, parentName: String?): String? =
            exact[Triple(c.type, parentName, c.name)] ?: unique[c.type to c.name]

        val parentIcons = categories.filter { it.parentId == null }
            .associate { it.id to it.icon.ifBlank { byName(it, null) ?: FALLBACK } }
        return categories.map { c ->
            when {
                c.icon.isNotBlank() -> c
                c.parentId == null -> c.copy(icon = parentIcons.getValue(c.id))
                else -> c.copy(icon = byName(c, byId[c.parentId]?.name) ?: parentIcons[c.parentId] ?: FALLBACK)
            }
        }
    }
}
