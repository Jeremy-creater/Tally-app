package app.tally.core.safety

import app.tally.core.safety.ApkScanner.Hit
import io.kotest.property.Arb
import io.kotest.property.arbitrary.byte
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.subsequence
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// WI-13: 发布包里不能带构建机的路径、用户名、邮箱。测试数据全是假的。
class ApkScannerTest {

    private val fixed = ApkScanner.needles(userHome = null, userName = null, gitEmail = null)

    private val cleanEntries: Map<String, ByteArray> = linkedMapOf(
        "classes.dex" to "dex\n035\u0000Lapp/tally/MainActivity;\u0000Landroidx/room/RoomDatabase;\u0000home\u0000Users".toByteArray(),
        "resources.arsc" to ByteArray(256) { it.toByte() },
        "res/raw/noise.bin" to ByteArray(512) { ((it * 37 + 11) % 251).toByte() },
    )

    // W13-01
    @Test
    fun `a Users path inside a dex string is reported with its entry and needle`() {
        val entries = mapOf("classes.dex" to "...\u0000/Users/someone/x...".toByteArray())
        assertEquals(listOf(Hit("classes.dex", "/Users/")), ApkScanner.scan(entries, fixed))
    }

    // W13-02
    @Test
    fun `clean ascii and binary entries produce no hits`() {
        val needles = ApkScanner.needles(userHome = "/Users/someone", userName = "alice", gitEmail = "a@b.c")
        assertEquals(listOf("/Users/", "/home/", "/Users/someone", "alice", "a@b.c"), needles)
        assertEquals(emptyList<Hit>(), ApkScanner.scan(cleanEntries, needles))
    }

    // W13-03
    @Test
    fun `runtime user name and git email become needles and blank ones are dropped`() {
        val needles = ApkScanner.needles(userHome = null, userName = "alice", gitEmail = "a@b.c")
        assertTrue(needles.containsAll(listOf("alice", "a@b.c")))
        val entries = cleanEntries + ("res/raw/x" to "contact: a@b.c\u0000".toByteArray())
        assertEquals(listOf(Hit("res/raw/x", "a@b.c")), ApkScanner.scan(entries, needles))

        assertEquals(fixed, ApkScanner.needles(userHome = null, userName = "", gitEmail = null))
        assertEquals(fixed, ApkScanner.needles(userHome = "  ", userName = "  ", gitEmail = " "))
        assertFalse(ApkScanner.needles(null, "  ", null).any { it.isBlank() })
        assertEquals(emptyList<Hit>(), ApkScanner.scan(cleanEntries, ApkScanner.needles(null, "", null)))
        // scan itself also ignores blank needles, whoever built the list
        assertEquals(emptyList<Hit>(), ApkScanner.scan(cleanEntries, listOf("", "  ")))
    }

    // W13-03 (decision): a bare user name shorter than 3 characters is not a needle — too many false hits.
    @Test
    fun `bare user name shorter than three characters is not used`() {
        assertEquals(fixed, ApkScanner.needles(userHome = null, userName = "bo", gitEmail = null))
        assertEquals(fixed + "bob", ApkScanner.needles(userHome = null, userName = "bob", gitEmail = null))
    }

    // W13-04
    @Test
    fun `home needle keeps its trailing slash`() {
        assertEquals(
            listOf(Hit("assets/a.txt", "/home/")),
            ApkScanner.scan(mapOf("assets/a.txt" to "x=/home/bob/y".toByteArray()), fixed),
        )
        assertEquals(emptyList<Hit>(), ApkScanner.scan(mapOf("assets/a.txt" to "/homework".toByteArray()), fixed))
    }

    // W13-05 law: a needle inserted anywhere in any entry is reported as exactly (entry, needle) — plus any
    // needle it contains; appending clean bytes to clean entries never creates a hit; blank needles are never used.
    private val needles = listOf("/Users/", "/home/", "", "/Users/someone", "a@b.c", "  ")

    // clean bytes: never '/' or '@', so no needle (UTF-8 or UTF-16) can form by chance
    private val cleanByte = Arb.byte().filter { it != '/'.code.toByte() && it != '@'.code.toByte() }
    private val cleanBytes = Arb.list(cleanByte, 0..64).map { it.toByteArray() }
    private val entryNames = listOf("classes.dex", "resources.arsc", "res/raw/a.bin", "META-INF/x.txt")
    private val cleanApk = Arb.subsequence(entryNames).filter { it.isNotEmpty() }.flatMap { names ->
        Arb.list(cleanBytes, names.size..names.size).map { bodies -> LinkedHashMap(names.zip(bodies).toMap()) }
    }

    @Test
    fun `a needle inserted at any offset of any entry is found exactly there`(): Unit = runBlocking {
        val case = cleanApk.flatMap { apk ->
            Arb.element(apk.keys.toList()).flatMap { name ->
                Arb.int(0..apk.getValue(name).size).map { offset -> Triple(apk, name, offset) }
            }
        }
        checkAll(case, Arb.element(needles.filter { it.isNotBlank() })) { (apk, name, offset), needle ->
            val body = apk.getValue(name)
            val dirty = LinkedHashMap(apk)
            dirty[name] = body.copyOfRange(0, offset) + needle.toByteArray() + body.copyOfRange(offset, body.size)
            val expected = needles.filter { it.isNotBlank() && needle.contains(it) }.map { Hit(name, it) }
            assertEquals(expected, ApkScanner.scan(dirty, needles))
        }
    }

    @Test
    fun `appending clean bytes to clean entries never creates a hit`(): Unit = runBlocking {
        checkAll(cleanApk, cleanBytes) { apk, extra ->
            assertEquals(emptyList<Hit>(), ApkScanner.scan(apk, needles))
            assertEquals(emptyList<Hit>(), ApkScanner.scan(apk.mapValues { it.value + extra }, needles))
        }
    }

    @Test
    fun `context shows readable text around the hit`() {
        val bytes = "abc\u0000/Users/someone/x\u0001def".toByteArray()
        val ctx = ApkScanner.context(bytes, "/Users/", radius = 8)
        assertTrue(ctx, ctx.contains("/Users/someone/x"))
        assertFalse(ctx, ctx.contains("\u0000"))
    }
}
