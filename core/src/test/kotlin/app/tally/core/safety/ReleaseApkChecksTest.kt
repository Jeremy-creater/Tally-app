package app.tally.core.safety

import app.tally.core.safety.ApkScanner.Hit
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// WI-13: the checks `:app:verifyReleaseApk` runs on the signed release APK. Fake data only.
class ReleaseApkChecksTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // Shape copied from `aapt2 dump permissions` on a debug build of this app.
    private val cleanDump = """
        package: app.tally
        uses-permission: name='android.permission.USE_BIOMETRIC'
        uses-permission: name='android.permission.USE_FINGERPRINT'
        permission: app.tally.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
        uses-permission: name='app.tally.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'
    """.trimIndent()

    private val internetDump = """
        package: app.tally
        uses-permission: name='android.permission.USE_BIOMETRIC'
        uses-permission: name='android.permission.INTERNET'
        uses-permission-sdk-23: name='android.permission.READ_MEDIA_IMAGES'
        uses-permission: name='android.permission.WRITE_EXTERNAL_STORAGE' maxSdkVersion='28'
    """.trimIndent()

    // W13-06
    @Test
    fun `aapt2 permission dump with INTERNET is a violation naming INTERNET`() {
        val violations = AaptPermissions.check(internetDump)
        assertEquals(
            listOf(
                ManifestViolation.ForbiddenPermission("android.permission.INTERNET"),
                ManifestViolation.ForbiddenPermission("android.permission.READ_MEDIA_IMAGES"),
                ManifestViolation.ForbiddenPermission("android.permission.WRITE_EXTERNAL_STORAGE"),
            ),
            violations,
        )
        assertTrue(violations.first().message.contains("android.permission.INTERNET"))
        assertEquals(emptyList<ManifestViolation>(), AaptPermissions.check(cleanDump))
    }

    @Test
    fun `permission dump is parsed into requested permissions only`() {
        assertEquals(
            listOf(
                "android.permission.USE_BIOMETRIC",
                "android.permission.USE_FINGERPRINT",
                "app.tally.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            ),
            AaptPermissions.parse(cleanDump),
        )
    }

    @Test
    fun `permission dump that is not aapt2 output fails closed`() {
        assertThrows(ManifestParseException::class.java) { AaptPermissions.check("") }
        assertThrows(ManifestParseException::class.java) { AaptPermissions.check("ERROR: dump failed") }
    }

    // W13-07
    @Test
    fun `signature compare normalises case and colons, names both on mismatch, and never skips when unset`() {
        assertEquals(CertResult.Match, CertCheck.compare("AB:CD:0F", "abcd0f"))
        assertEquals(CertResult.Match, CertCheck.compare("abcd0f", "AB:CD:0F"))

        val mismatch = CertCheck.compare("00:11", "abcd0f")
        assertTrue(mismatch is CertResult.Failed)
        val msg = (mismatch as CertResult.Failed).message
        assertTrue(msg, msg.contains("00:11") && msg.contains("abcd0f"))

        for (unset in listOf(null, "", "   ")) {
            val r = CertCheck.compare(unset, "abcd0f")
            assertTrue("$unset -> $r", r is CertResult.Failed && r.message.contains("未配置"))
        }
    }

    @Test
    fun `apksigner output yields the distinct signer certificate digests`() {
        val modern = """
            V2 Signer: certificate DN: C=US, O=Android, CN=Fake
            V2 Signer: certificate SHA-256 digest: 0bfb4ebe01ef
            V2 Signer: certificate SHA-1 digest: 01af7e7d
            V3 Signer: certificate SHA-256 digest: 0bfb4ebe01ef
        """.trimIndent()
        assertEquals(listOf("0bfb4ebe01ef"), CertCheck.parseApksigner(modern))
        val legacy = "Signer #1 certificate DN: CN=Fake\nSigner #1 certificate SHA-256 digest: aa11\n"
        assertEquals(listOf("aa11"), CertCheck.parseApksigner(legacy))
        assertEquals(emptyList<String>(), CertCheck.parseApksigner("DOES NOT VERIFY"))
    }

    private fun fixtureApk(): File {
        val apk = tmp.newFile("fixture.apk")
        val clean = ByteArray(300) { ((it * 7) % 200 + 50).toByte() }
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex").apply { method = ZipEntry.DEFLATED })
            zip.write(("dex\n035\u0000" + "padding ".repeat(50) + "\u0000/Users/someone/x\u0000").toByteArray())
            zip.closeEntry()
            zip.putNextEntry(
                ZipEntry("res/raw/clean.bin").apply {
                    method = ZipEntry.STORED
                    size = clean.size.toLong()
                    compressedSize = clean.size.toLong()
                    crc = CRC32().apply { update(clean) }.value
                },
            )
            zip.write(clean)
            zip.closeEntry()
        }
        return apk
    }

    // W13-09
    @Test
    fun `real zip reader inflates deflated entries and reads stored ones`() {
        val entries = ApkZipReader.read(fixtureApk())
        assertEquals(listOf("classes.dex", "res/raw/clean.bin"), entries.keys.toList())
        assertEquals(300, entries.getValue("res/raw/clean.bin").size)
        assertEquals(
            listOf(Hit("classes.dex", "/Users/")),
            ApkScanner.scan(entries, ApkScanner.needles(null, null, null)),
        )
    }

    // Command-line entry used by the Gradle task: every failure is listed and the exit code is non-zero.
    private val goodSigner = "V2 Signer: certificate SHA-256 digest: abcd0f\n"

    private fun cleanApk(): File {
        val apk = tmp.newFile()
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000Lapp/tally/MainActivity;".toByteArray())
            zip.closeEntry()
        }
        return apk
    }

    private fun inputs(apk: File = cleanApk(), dump: String = cleanDump, signer: String = goodSigner, exit: Int = 0, expected: String? = "AB:CD:0F") =
        ReleaseApkCheckCli.Inputs(apk, dump, signer, exit, expected, ApkScanner.needles("/Users/someone", "alice", "a@b.c"))

    @Test
    fun `cli passes a clean signed apk`() {
        val out = StringBuilder()
        assertEquals(out.toString(), 0, ReleaseApkCheckCli.run(inputs(), out))
    }

    @Test
    fun `cli fails and names the leak, the permission, and the certificate`() {
        val out = StringBuilder()
        val code = ReleaseApkCheckCli.run(inputs(apk = fixtureApk(), dump = internetDump, expected = "00:11"), out)
        assertEquals(out.toString(), 1, code)
        val text = out.toString()
        assertTrue(text, text.contains("classes.dex") && text.contains("/Users/someone"))
        assertTrue(text, text.contains("android.permission.INTERNET"))
        assertTrue(text, text.contains("00:11") && text.contains("abcd0f"))
    }

    @Test
    fun `cli fails when the certificate is not configured or apksigner rejects the apk`() {
        val unset = StringBuilder()
        assertEquals(1, ReleaseApkCheckCli.run(inputs(expected = null), unset))
        assertTrue(unset.toString(), unset.contains("未配置"))

        val rejected = StringBuilder()
        assertEquals(1, ReleaseApkCheckCli.run(inputs(signer = "DOES NOT VERIFY", exit = 1), rejected))

        val twoSigners = StringBuilder()
        val two = "Signer #1 certificate SHA-256 digest: abcd0f\nSigner #2 certificate SHA-256 digest: 1234\n"
        assertEquals(1, ReleaseApkCheckCli.run(inputs(signer = two), twoSigners))
    }

    @Test
    fun `cli fails closed on an unreadable apk or a broken permission dump`() {
        val notZip = tmp.newFile("broken.apk").apply { writeText("not a zip") }
        assertEquals(2, ReleaseApkCheckCli.run(inputs(apk = notZip), StringBuilder()))
        assertEquals(2, ReleaseApkCheckCli.run(inputs(apk = File(tmp.root, "missing.apk")), StringBuilder()))
        assertEquals(2, ReleaseApkCheckCli.run(inputs(dump = "ERROR"), StringBuilder()))
    }
}
