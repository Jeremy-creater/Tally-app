package app.tally.core.safety

import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.subsequence
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DataExtractionRulesPolicyTest {

    private val complete: String =
        requireNotNull(javaClass.getResource("/safety/rules-complete.xml")) { "缺少测试夹具 rules-complete.xml" }.readText()

    private val sections = listOf("cloud-backup", "device-transfer")
    private val domains = listOf("root", "file", "database", "sharedpref", "external")
    private val allPairs = sections.flatMap { s -> domains.map { d -> s to d } }

    private fun rulesWith(pairs: Collection<Pair<String, String>>, noise: Boolean = false): String = buildString {
        append("<data-extraction-rules>\n")
        for (section in sections) {
            append("  <$section>\n")
            if (noise) {
                append("""    <include domain="file" path="." />""").append('\n')
                append("""    <exclude domain="unrelated" path="." />""").append('\n')
            }
            for ((s, d) in pairs) if (s == section) append("""    <exclude domain="$d" path="." />""").append('\n')
            append("  </$section>\n")
        }
        append("</data-extraction-rules>\n")
    }

    // W1-12
    @Test
    fun `complete rules have no violations`() {
        assertEquals(emptyList<MissingExclusion>(), DataExtractionRulesPolicy.check(complete))
    }

    // W1-13
    @Test
    fun `one missing device-transfer domain is reported by section and domain`() {
        val deviceStart = complete.indexOf("<device-transfer>")
        val xml = complete.substring(0, deviceStart) +
            complete.substring(deviceStart).replaceFirst("""<exclude domain="database" path="." />""", "")
        val violations = DataExtractionRulesPolicy.check(xml)
        assertEquals(listOf(MissingExclusion("device-transfer", "database")), violations)
        assertTrue(violations.single().message.contains("device-transfer"))
        assertTrue(violations.single().message.contains("database"))
    }

    // W1-13
    @Test
    fun `absent device-transfer section yields five violations naming it`() {
        val xml = complete.replace(Regex("<device-transfer>.*</device-transfer>", RegexOption.DOT_MATCHES_ALL), "")
        val violations = DataExtractionRulesPolicy.check(xml)
        assertEquals(domains.map { MissingExclusion("device-transfer", it) }.toSet(), violations.toSet())
        assertEquals(5, violations.size)
        assertTrue(violations.all { it.message.contains("device-transfer") })
    }

    // W1-13
    @Test
    fun `malformed rules fail closed`() {
        assertThrows(RulesParseException::class.java) { DataExtractionRulesPolicy.check("<data-extraction-rules>") }
    }

    // added: an exclude without path covers the whole domain (that is how the app's own resource is written)
    @Test
    fun `exclude without path counts as whole domain`() {
        val xml = complete.replace(""" path="."""", "")
        assertEquals(emptyList<MissingExclusion>(), DataExtractionRulesPolicy.check(xml))
    }

    // added: excluding one file inside a domain is not excluding the domain
    @Test
    fun `exclude of a sub-path does not count`() {
        val xml = complete.replaceFirst("""<exclude domain="root" path="." />""", """<exclude domain="root" path="notes.txt" />""")
        assertEquals(listOf(MissingExclusion("cloud-backup", "root")), DataExtractionRulesPolicy.check(xml))
    }

    private fun withDeviceTransferDatabaseExclude(replacement: String): String {
        val deviceStart = complete.indexOf("<device-transfer>")
        return complete.substring(0, deviceStart) +
            complete.substring(deviceStart).replaceFirst("""<exclude domain="database" path="." />""", replacement)
    }

    // W1-13b
    @Test
    fun `device-transfer database exclude of one file does not count`() {
        val xml = withDeviceTransferDatabaseExclude("""<exclude domain="database" path="tally.db" />""")
        assertEquals(listOf(MissingExclusion("device-transfer", "database")), DataExtractionRulesPolicy.check(xml))
    }

    // W1-13b
    @Test
    fun `device-transfer database exclude with path dot counts`() {
        val xml = withDeviceTransferDatabaseExclude("""<exclude domain="database" path="." />""")
        assertEquals(emptyList<MissingExclusion>(), DataExtractionRulesPolicy.check(xml))
    }

    // W1-13b
    @Test
    fun `device-transfer database exclude without path counts`() {
        val xml = withDeviceTransferDatabaseExclude("""<exclude domain="database" />""")
        assertEquals(emptyList<MissingExclusion>(), DataExtractionRulesPolicy.check(xml))
    }

    // W1-14
    @Test
    fun `violations are exactly the required pairs not excluded, noise never matters`(): Unit = runBlocking {
        checkAll(Arb.subsequence(allPairs), Arb.boolean()) { present, noise ->
            val violations = DataExtractionRulesPolicy.check(rulesWith(present, noise))
            val expected = allPairs.toSet() - present.toSet()
            assertEquals(expected, violations.map { it.section to it.domain }.toSet())
            assertEquals("no duplicates", expected.size, violations.size)
        }
    }
}
