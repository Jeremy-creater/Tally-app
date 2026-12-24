package app.tally.core.money

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 金额和汇率代码里不许出现浮点类型。 */
class MoneySourceScanTest {

    private val forbidden = Regex("""\b(Float|Double)\b|\.to(Float|Double)\(""")

    private fun hits(text: String): List<String> = text.lines().filter { forbidden.containsMatchIn(it) }

    // W2-26
    @Test
    fun `detector catches a floating-point declaration`() {
        assertEquals(1, hits("val x: Double = 1.0").size)
    }

    // W2-26
    @Test
    fun `money sources use no floating-point types`() {
        // Gradle runs tests with the module directory (core/) as working directory.
        val dir = File("src/main/kotlin/app/tally/core/money")
        assertTrue("money source folder not found at ${dir.absolutePath}", dir.isDirectory)
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("expected at least 7 money source files, found ${files.size}", files.size >= 7)
        val found = files.flatMap { f -> hits(f.readText()).map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    private fun investSources(): List<File> {
        val dir = File("src/main/kotlin/app/tally/core/invest")
        assertTrue("invest source folder not found at ${dir.absolutePath}", dir.isDirectory)
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    @Test
    fun `M7-1_25 no floating point anywhere in core invest`() {
        val files = investSources()
        assertTrue("expected at least 6 invest source files, found ${files.size}", files.size >= 6)
        val found = files.flatMap { f -> hits(f.readText()).map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `M7-1_26 the scan detector catches toDouble and Float`() {
        assertEquals(1, hits("val x = q.toDouble()").size)
        assertEquals(1, hits("fun f(a: Float)").size)
    }

    private val clockRead = Regex(
        """\b(Instant|LocalDate|LocalDateTime|ZonedDateTime|OffsetDateTime|Year|YearMonth|MonthDay)\.now\(""" +
            """|System\.currentTimeMillis\(|System\.nanoTime\(|Clock\.system""",
    )

    private fun clockHits(text: String): List<String> = text.lines().filter { clockRead.containsMatchIn(it) }

    @Test
    fun `M7-1_27 invest code never reads the system clock`() {
        for (line in listOf(
            "val y = Year.now(zone).value",
            "LocalDate.now()",
            "Instant.now()",
            "System.currentTimeMillis()",
            "Clock.systemDefaultZone()",
            "ZonedDateTime.now(z)",
        )) {
            assertEquals("detector must catch: $line", 1, clockHits(line).size)
        }
        val core = investSources()
        assertTrue("expected core invest sources", core.isNotEmpty())
        // L13: app-side investment sources (app/src/main/java/app/tally/**/invest/**) are held to the same rule.
        // They must pass the injected ledger clock (LedgerFiles.now) to core. The glob may match nothing until
        // the data/UI work items add files; the app source root itself must exist so the scan cannot go vacuous
        // through a wrong path.
        val appRoot = File("../app/src/main/java/app/tally")
        assertTrue("app source root not found at ${appRoot.absolutePath}", appRoot.isDirectory)
        val app = appRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.relativeTo(appRoot).invariantSeparatorsPath.split('/').dropLast(1).contains("invest") }
            .toList()
        val found = (core + app).flatMap { f -> clockHits(f.readText()).map { "${f.path}: $it" } }
        assertEquals(emptyList<String>(), found)
    }
}
