package app.tally.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 升级脚本只能用安卓 10 自带的 SQLite 3.22 认识的语句（PRD 硬规则 3）：`RENAME COLUMN`（3.25 才有）和
 * `DROP COLUMN`（3.35 才有）在 Migrations.kt 的代码里（注释不算）一处都不能出现。电脑上的 SQLite 比 3.22 新，
 * 跑升级测试发现不了这类问题，所以直接查源码。
 */
class MigrationSqlGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 相对 app 模块目录（Gradle 跑测试时的工作目录），不写本机绝对路径。 */
    private val migrationsFile = File("src/main/java/app/tally/data/Migrations.kt")

    // 2.G1
    @Test
    fun `Migrations kt has no RENAME COLUMN or DROP COLUMN outside comments`() {
        val text = readMigrationsSource(migrationsFile)
        assertTrue("读到的不是升级脚本文件：${migrationsFile.absoluteFile}", text.contains("object Migrations"))
        assertEquals(
            "Migrations.kt 里不能有 RENAME/DROP COLUMN（安卓 10 的 SQLite 3.22 不认），出现在这些行",
            emptyList<Int>(),
            forbiddenLines(text),
        )
    }

    // 2.G2
    @Test
    fun `a missing or empty source file fails instead of passing`() {
        val missing = assertThrows(AssertionError::class.java) { readMigrationsSource(File(tmp.root, "nope.kt")) }
        assertTrue(missing.message, missing.message!!.contains("找不到"))

        val empty = tmp.newFile("empty.kt")
        val e1 = assertThrows(AssertionError::class.java) { readMigrationsSource(empty) }
        assertTrue(e1.message, e1.message!!.contains("是空的"))

        val blank = tmp.newFile("blank.kt").apply { writeText("  \n\t \n") }
        val e2 = assertThrows(AssertionError::class.java) { readMigrationsSource(blank) }
        assertTrue(e2.message, e2.message!!.contains("是空的"))
    }

    // 2.G3
    @Test
    fun `the scanner flags code and ignores comments and RENAME TO`() {
        val samples = listOf(
            "db.execSQL(\"ALTER TABLE t RENAME COLUMN a TO b\")" to listOf(1),
            "alter table t rename   column a to b" to listOf(1),
            "x\nALTER TABLE t DROP\n  COLUMN a" to listOf(2),
            "// ALTER TABLE t RENAME COLUMN a TO b" to emptyList(),
            "/* RENAME COLUMN\n DROP COLUMN */ val x = 1" to emptyList(),
            "/** KDoc: we no longer use RENAME COLUMN */" to emptyList(),
            "ALTER TABLE `invest_trade_new` RENAME TO `invest_trade`" to emptyList(),
            "ALTER TABLE t ADD COLUMN c INTEGER" to emptyList(),
            // 字符串里的 // 不是注释，后面的语句照样要查到
            "db.execSQL(\"x // y\"); db.execSQL(\"ALTER TABLE t DROP COLUMN a\")" to listOf(1),
            "val a = 1\n/* c */ db.execSQL(\"ALTER TABLE t RENAME COLUMN a TO b\") // tail" to listOf(2),
        )
        for ((sample, expected) in samples) {
            assertEquals(sample, expected, forbiddenLines(sample))
        }
    }

    companion object {
        private val FORBIDDEN = Regex("""\b(RENAME|DROP)\s+COLUMN\b""", RegexOption.IGNORE_CASE)

        /** 读源码；找不到或是空的就直接失败，不让检查在什么都没读到时通过。 */
        fun readMigrationsSource(file: File): String {
            if (!file.isFile) fail("找不到升级脚本源码：${file.absoluteFile}")
            val text = file.readText()
            if (text.isBlank()) fail("升级脚本源码是空的：${file.absoluteFile}")
            return text
        }

        /** 去掉注释后，出现 RENAME COLUMN / DROP COLUMN 的行号（从 1 数，按匹配开头所在的行）。 */
        fun forbiddenLines(source: String): List<Int> {
            val code = stripComments(source)
            return FORBIDDEN.findAll(code).map { m -> code.substring(0, m.range.first).count { it == '\n' } + 1 }.distinct().toList()
        }

        /** 把 // 和 /* */ 注释换成空格（换行保留，行号不变）；字符串和字符字面量里的内容原样保留。 */
        private fun stripComments(s: String): String {
            val out = StringBuilder(s.length)
            var i = 0
            fun blank(c: Char) = out.append(if (c == '\n') '\n' else ' ')
            while (i < s.length) {
                when {
                    s.startsWith("//", i) -> {
                        while (i < s.length && s[i] != '\n') blank(s[i++])
                    }
                    s.startsWith("/*", i) -> {
                        var depth = 0
                        while (i < s.length) {
                            if (s.startsWith("/*", i)) { depth++; blank(s[i++]); blank(s[i++]); continue }
                            if (s.startsWith("*/", i)) { depth--; blank(s[i++]); blank(s[i++]); if (depth == 0) break; continue }
                            blank(s[i++])
                        }
                    }
                    s.startsWith("\"\"\"", i) -> {
                        val end = s.indexOf("\"\"\"", i + 3).let { if (it < 0) s.length else it + 3 }
                        out.append(s, i, end); i = end
                    }
                    s[i] == '"' || s[i] == '\'' -> {
                        val q = s[i]
                        out.append(s[i++])
                        while (i < s.length && s[i] != q && s[i] != '\n') {
                            if (s[i] == '\\' && i + 1 < s.length) out.append(s[i++])
                            out.append(s[i++])
                        }
                        if (i < s.length) out.append(s[i++])
                    }
                    else -> out.append(s[i++])
                }
            }
            return out.toString()
        }
    }
}
