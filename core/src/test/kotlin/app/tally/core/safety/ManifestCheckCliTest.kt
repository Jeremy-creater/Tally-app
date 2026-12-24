package app.tally.core.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// W1-10 support: the command-line entry the Gradle task `:app:verifyReleaseManifest` runs.
class ManifestCheckCliTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val clean: String =
        requireNotNull(javaClass.getResource("/safety/manifest-clean.xml")).readText()

    private fun file(content: String) = tmp.newFile().apply { writeText(content) }

    @Test
    fun `clean manifest exits 0`() {
        val out = StringBuilder()
        assertEquals(0, ManifestCheckCli.run(listOf(file(clean).path), out))
    }

    @Test
    fun `forbidden permission exits 1 and names it`() {
        val bad = clean.replace(
            "<!--EXTRA_PERMISSIONS-->",
            """<uses-permission android:name="android.permission.INTERNET" />""",
        )
        val out = StringBuilder()
        assertEquals(1, ManifestCheckCli.run(listOf(file(bad).path), out))
        assertTrue(out.toString(), out.contains("android.permission.INTERNET"))
    }

    @Test
    fun `missing file fails closed`() {
        val out = StringBuilder()
        assertEquals(2, ManifestCheckCli.run(listOf(tmp.root.resolve("nope.xml").path), out))
        assertTrue(out.toString(), out.contains("nope.xml"))
    }

    @Test
    fun `malformed file fails closed`() {
        val out = StringBuilder()
        assertEquals(2, ManifestCheckCli.run(listOf(file("<manifest").path), out))
    }

    @Test
    fun `wrong argument count fails closed`() {
        assertEquals(2, ManifestCheckCli.run(emptyList(), StringBuilder()))
    }
}
