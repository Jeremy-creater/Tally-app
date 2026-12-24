package app.tally.core.category

import app.tally.core.entry.EntryType

/** 一个默认一级分类和它的二级分类（按显示顺序）。 */
data class DefaultCategory(val name: String, val children: List<String> = emptyList())

/** 新装 App 时写入的默认分类，见 PRD 6.2 / 6.3。 */
object DefaultCategories {
    val expense: List<DefaultCategory> = listOf(
        DefaultCategory("餐饮", listOf("三餐", "买菜做饭", "零食水果")),
        DefaultCategory("居住", listOf("房贷", "物业费", "水费", "电费", "燃气费", "维修装修")),
        DefaultCategory("交通", listOf("车贷", "充电", "停车过路", "车险", "保养维修", "公共交通", "打车")),
        DefaultCategory("购物", listOf("日用品", "服饰鞋包", "美妆个护", "数码电器", "家居家纺")),
        DefaultCategory("通讯订阅", listOf("话费", "宽带", "会员订阅")),
        DefaultCategory("医疗健康", listOf("看病", "药品", "体检", "运动健身")),
        DefaultCategory("学习", listOf("书籍", "课程", "考试认证")),
        DefaultCategory("娱乐", listOf("电影演出", "游戏", "旅行出游", "其他娱乐")),
        DefaultCategory("人情", listOf("孝敬长辈", "红包礼金", "请客聚餐", "送礼")),
        DefaultCategory("金融", listOf("人身保险", "手续费", "利息", "投资亏损")),
        DefaultCategory("其他", listOf("其他")),
    )

    val income: List<DefaultCategory> = listOf("工资", "年终奖", "副业", "投资理财", "其他").map { DefaultCategory(it) }

    fun of(type: EntryType): List<DefaultCategory> = when (type) {
        EntryType.EXPENSE -> expense
        EntryType.INCOME -> income
    }
}
