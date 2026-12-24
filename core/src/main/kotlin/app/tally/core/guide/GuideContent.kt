package app.tally.core.guide

/** 记账说明里的一条：什么情况，怎么记。 */
data class GuideRule(val situation: String, val how: String)

/** “记账说明”页的内容，和 PRD 6.4 一字不差（有测试对照 PRD）。 */
object GuideContent {
    val rules: List<GuideRule> = listOf(
        GuideRule("房贷、车贷每月还款", "整笔记一笔支出，分别记到“居住-房贷”“交通-车贷”"),
        GuideRule("还信用卡、卡和卡之间互转", "不记。消费时已经记过"),
        GuideRule("买入或卖出理财", "本金不记，只把赚的记成“投资理财”收入，亏的记成“金融-投资亏损”支出"),
        GuideRule("退款", "不单独记，直接修改或删除原来那一笔"),
        GuideRule("替别人垫付后收回", "只记自己承担的部分"),
    )
}
