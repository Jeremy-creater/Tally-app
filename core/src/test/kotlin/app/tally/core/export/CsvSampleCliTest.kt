package app.tally.core.export

import app.tally.core.money.Currency
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 给人看的样例 CSV：`:core:writeCsvSample` 跑的命令行入口。数据是假的。 */
class CsvSampleCliTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `writes the exporter output for the fake sample rows`() {
        val target = tmp.root.resolve("sub/dir/sample.csv")
        val out = StringBuilder()
        assertEquals(0, CsvSampleCli.run(listOf(target.path), out))
        assertArrayEquals(CsvExporter.export(CsvSampleCli.rows, CsvSampleCli.zone), target.readBytes())
        assertTrue(out.toString(), out.contains(target.path))
    }

    @Test
    fun `sample covers the cases worth reviewing`() {
        val rows = CsvSampleCli.rows
        assertTrue(rows.any { it.currency == Currency.USD && it.tags.size >= 2 && it.note.contains(',') && it.note.contains('"') })
        assertTrue(rows.any { it.childCategory.isEmpty() })
        assertTrue(rows.any { it.type == app.tally.core.entry.EntryType.INCOME })
        assertTrue(rows.size >= 8)
    }

    @Test
    fun `wrong arguments exit 2`() {
        val out = StringBuilder()
        assertEquals(2, CsvSampleCli.run(emptyList(), out))
        assertTrue(out.isNotEmpty())
    }
}
