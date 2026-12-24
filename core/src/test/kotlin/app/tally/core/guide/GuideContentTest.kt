package app.tally.core.guide

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** “记账说明”页的内容和 PRD 6.4 一字不差。 */
class GuideContentTest {
    // W7-17
    @Test
    fun `guide has the five PRD 6_4 rules in order`() {
        assertEquals(
            listOf("房贷、车贷每月还款", "还信用卡、卡和卡之间互转", "买入或卖出理财", "退款", "替别人垫付后收回"),
            GuideContent.rules.map { it.situation },
        )
        assertEquals(
            listOf(
                "整笔记一笔支出，分别记到“居住-房贷”“交通-车贷”",
                "不记。消费时已经记过",
                "本金不记，只把赚的记成“投资理财”收入，亏的记成“金融-投资亏损”支出",
                "不单独记，直接修改或删除原来那一笔",
                "只记自己承担的部分",
            ),
            GuideContent.rules.map { it.how },
        )
    }

    // W7-17: the PRD table itself is the source of truth; if the PRD changes, this fails until the guide follows.
    @Test
    fun `guide matches the table in PRD section 6_4`() {
        // Gradle runs tests with the module directory (core/) as working directory.
        val prd = File("../docs/PRD.md")
        assertTrue("PRD not found at ${prd.absolutePath}", prd.isFile)
        val section = prd.readText().substringAfter("### 6.4 ").substringBefore("\n## ")
        val rows = section.lines()
            .filter { it.startsWith("|") && !it.startsWith("|---") }
            .drop(1) // header
            .map { line -> line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() } }
        assertEquals(5, rows.size)
        assertEquals(rows.map { GuideRule(it[0], it[1]) }, GuideContent.rules)
    }
}
