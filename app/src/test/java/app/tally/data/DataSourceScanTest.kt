package app.tally.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 源码检查：不许“结构不匹配就清库重建”；数据层不许用浮点类型存金额。 */
class DataSourceScanTest {

    // Gradle runs app unit tests with the module directory (app/) as working directory.
    private fun ktFiles(path: String): List<File> {
        val dir = File(path)
        assertTrue("source folder not found at ${dir.absolutePath}", dir.isDirectory)
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private val floating = Regex("""\b(Float|Double)\b|\.to(Float|Double)\(""")

    // W3-11
    @Test
    fun `no destructive migration fallback anywhere in app sources`() {
        val files = ktFiles("src/main")
        assertTrue("expected app sources, found none", files.isNotEmpty())
        val hits = files.filter { it.readText().contains("fallbackToDestructiveMigration") }.map { it.name }
        assertEquals(emptyList<String>(), hits)
    }

    // W3-11
    @Test
    fun `data layer uses no floating-point types`() {
        val files = ktFiles("src/main/java/app/tally/data")
        assertTrue("expected data-layer sources, found none", files.isNotEmpty())
        val hits = files.flatMap { f -> f.readLines().filter { floating.containsMatchIn(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), hits)
    }

    // M7-1_27 (L13): 投资账本的 app 代码只用注入的账本时钟，不读系统时钟。
    @Test
    fun `M7-1_27 app invest sources never read the system clock`() {
        val clock = Regex(
            """\b(Instant|LocalDate|LocalDateTime|ZonedDateTime|OffsetDateTime|Year|YearMonth|MonthDay)\.now\(""" +
                """|System\.currentTimeMillis\(|System\.nanoTime\(|Clock\.system""",
        )
        val files = ktFiles("src/main/java/app/tally").filter { "invest" in it.invariantSeparatorsPath.split('/') }
        assertTrue("expected invest sources, found none", files.isNotEmpty())
        val hits = files.flatMap { f -> f.readLines().filter { clock.containsMatchIn(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), hits)
        assertTrue(clock.containsMatchIn("val y = Year.now(zone).value"))
        assertTrue(clock.containsMatchIn("System.currentTimeMillis()"))
    }

    // W3-11: the detectors themselves work.
    @Test
    fun `detectors catch their targets`() {
        assertTrue(floating.containsMatchIn("val rate: Double = 7.1"))
        assertTrue("x.fallbackToDestructiveMigrationOnDowngrade()".contains("fallbackToDestructiveMigration"))
    }
}
