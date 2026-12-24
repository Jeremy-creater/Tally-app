package app.tally.core.invest

import app.tally.core.invest.InvestCurrency.CNY
import app.tally.core.invest.InvestCurrency.USD
import app.tally.core.invest.InvestNameGen.cp
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SecurityRulesTest {
    private val existing = listOf(SecurityKey(1, "沪深300ETF", "510300"), SecurityKey(2, "BTC", ""))
    private val twenty = "一二三四五六七八九十甲乙丙丁戊己庚辛壬癸"
    private val sixteen = "ABCDEFGHIJKLMNOP"

    @Test
    fun `M7-7_04 security name boundaries and uniqueness`() {
        val cases = listOf(
            Triple(twenty, null, SecurityNameResult.Ok(twenty)),
            Triple(" $twenty ", null, SecurityNameResult.Ok(twenty)),
            Triple(twenty + "子", null, SecurityNameResult.NameTooLong),
            Triple("📈".repeat(20), null, SecurityNameResult.Ok("📈".repeat(20))),
            Triple("📈".repeat(21), null, SecurityNameResult.NameTooLong),
            Triple(" ", null, SecurityNameResult.NameBlank),
            Triple("", null, SecurityNameResult.NameBlank),
            Triple("btc", null, SecurityNameResult.NameDuplicate),
            Triple("ETH", null, SecurityNameResult.Ok("ETH")),
            Triple("沪深300etf", 1L, SecurityNameResult.Ok("沪深300etf")),
            Triple("沪深300etf", 2L, SecurityNameResult.NameDuplicate),
        )
        for ((raw, self, expected) in cases) {
            assertEquals("name '$raw' self=$self", expected, SecurityRules.name(raw, existing, self))
        }
    }

    @Test
    fun `M7-7_04 security code boundaries and uniqueness`() {
        val cases = listOf(
            Triple("", null, SecurityCodeResult.Ok(null)),
            Triple("  ", null, SecurityCodeResult.Ok(null)),
            Triple(sixteen, null, SecurityCodeResult.Ok(sixteen)),
            Triple(sixteen + "Q", null, SecurityCodeResult.CodeTooLong),
            Triple("510300", null, SecurityCodeResult.CodeDuplicate),
            Triple(" 510300 ", null, SecurityCodeResult.CodeDuplicate),
            Triple(" msft ", null, SecurityCodeResult.Ok("msft")),
            Triple("510300", 1L, SecurityCodeResult.Ok("510300")),
        )
        for ((raw, self, expected) in cases) {
            assertEquals("code '$raw' self=$self", expected, SecurityRules.code(raw, existing, self))
        }
    }

    @Test
    fun `M7-7_04 a new security with an empty code does not clash with another empty code`() {
        assertEquals(SecurityNameResult.Ok("ETH"), SecurityRules.name("ETH", existing))
        assertEquals(SecurityCodeResult.Ok(null), SecurityRules.code("", existing))
        // Self id 1 renamed to "沪深300etf" keeping code "510300".
        assertEquals(SecurityNameResult.Ok("沪深300etf"), SecurityRules.name("沪深300etf", existing, 1))
        assertEquals(SecurityCodeResult.Ok("510300"), SecurityRules.code("510300", existing, 1))
    }

    private val msft = SecurityKey(10, "微软", "MSFT")
    private val p1 = PortfolioRef(1, CNY)
    private val p2 = PortfolioRef(2, USD)
    private val p3 = PortfolioRef(3, CNY)
    private val aapl = SecurityKey(20, "苹果", "AAPL")

    @Test
    fun `M7-7_05 move rule (D10)`() {
        data class Move(val label: String, val sec: SecurityKey, val trades: Boolean, val to: PortfolioRef, val there: List<SecurityKey>, val expected: SecurityMoveResult)
        val cases = listOf(
            Move("CNY → CNY with trades", msft, true, p3, listOf(aapl), SecurityMoveResult.Ok),
            Move("CNY → USD with trades", msft, true, p2, listOf(aapl), SecurityMoveResult.CurrencyMismatch(CNY, USD)),
            Move("CNY → USD no trades", msft, false, p2, listOf(aapl), SecurityMoveResult.Ok),
            Move("same code ignoring case", msft, false, p3, listOf(SecurityKey(21, "Microsoft", " msft")), SecurityMoveResult.CodeClash),
            Move("same name", msft, false, p3, listOf(SecurityKey(22, "微软", "MSFT2")), SecurityMoveResult.NameClash),
            Move("same name ignoring case", SecurityKey(12, "Apple", null), false, p3, listOf(SecurityKey(23, "APPLE", "X")), SecurityMoveResult.NameClash),
            Move("own portfolio", msft, true, p1, listOf(msft, aapl), SecurityMoveResult.Ok),
            Move("both codes blank", SecurityKey(11, "测试股", null), true, p3, listOf(SecurityKey(24, "其他", ""), SecurityKey(25, "又一个", null)), SecurityMoveResult.Ok),
            Move("blank vs whitespace code", SecurityKey(13, "测试股", "  "), false, p3, listOf(SecurityKey(26, "其他", " ")), SecurityMoveResult.Ok),
        )
        for (m in cases) {
            assertEquals(m.label, m.expected, SecurityRules.move(m.sec, m.trades, p1, m.to, m.there))
        }
    }

    @Test
    fun `M7-7_06 security name and code laws over generated input`(): Unit = runBlocking {
        checkAll(PropTestConfig(iterations = 1000), Arb.long()) { seed ->
            val rnd = Random(seed xor 0x5EED)
            // Name: the M7-7.03 relations with the 1..20 limit.
            val n = InvestNameGen.sample(seed, SecurityRules.NAME_MAX)
            val nameOthers = n.others.map { (id, name) -> SecurityKey(id, name, null) }
            val name = { raw: String, self: Long? -> SecurityRules.name(raw, nameOthers, self) }
            val tn = n.raw.trim()
            val expectedName = when {
                tn.isEmpty() -> SecurityNameResult.NameBlank
                cp(tn) > SecurityRules.NAME_MAX -> SecurityNameResult.NameTooLong
                n.others.any { (id, o) -> id != n.selfId && o.equals(tn, true) } -> SecurityNameResult.NameDuplicate
                else -> SecurityNameResult.Ok(tn)
            }
            val rn = name(n.raw, n.selfId)
            assertEquals("name '${n.raw}' ${n.others}", expectedName, rn)
            assertEquals(rn, name(tn, n.selfId))
            if (rn is SecurityNameResult.Ok) assertEquals(rn, name(rn.name, n.selfId))
            for ((id, own) in n.others) {
                val v = InvestNameGen.caseVariant(rnd, own)
                if (n.others.none { (o, x) -> o != id && x.equals(v, true) }) assertEquals(SecurityNameResult.Ok(v), name(v, id))
            }

            // Code: same generator, 0..16, and other securities that have blank codes.
            val c = InvestNameGen.sample(seed xor 0xC0DE, SecurityRules.CODE_MAX)
            val blanks = listOf(SecurityKey(100, "无代码一", null), SecurityKey(101, "无代码二", ""), SecurityKey(102, "无代码三", " 　"))
            val codeOthers = c.others.map { (id, code) -> SecurityKey(id, "名$id", code) } + blanks
            val code = { raw: String, self: Long? -> SecurityRules.code(raw, codeOthers, self) }
            val tc = c.raw.trim()
            val expectedCode = when {
                tc.isEmpty() -> SecurityCodeResult.Ok(null)
                cp(tc) > SecurityRules.CODE_MAX -> SecurityCodeResult.CodeTooLong
                c.others.any { (id, o) -> id != c.selfId && o.equals(tc, true) } -> SecurityCodeResult.CodeDuplicate
                else -> SecurityCodeResult.Ok(tc)
            }
            val rc = code(c.raw, c.selfId)
            assertEquals("code '${c.raw}' ${c.others}", expectedCode, rc)
            assertEquals(rc, code(tc, c.selfId))
            if (rc is SecurityCodeResult.Ok && rc.code != null) assertEquals(rc, code(rc.code!!, c.selfId))
            if (c.raw.isBlank()) assertNotEquals(SecurityCodeResult.CodeDuplicate, rc)
            for ((id, own) in c.others) {
                val v = InvestNameGen.caseVariant(rnd, own)
                if (c.others.none { (o, x) -> o != id && x.equals(v, true) }) assertEquals(SecurityCodeResult.Ok(v), code(v, id))
            }
        }
    }
}
