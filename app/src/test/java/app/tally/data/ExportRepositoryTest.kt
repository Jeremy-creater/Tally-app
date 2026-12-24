package app.tally.data

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tally.core.entry.EntryType
import app.tally.core.export.CsvExporter
import app.tally.core.export.DateRangeFilter
import app.tally.core.export.ExportRow
import app.tally.core.money.Currency
import app.tally.ui.UiFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.time.LocalDate

/** 导出到用户选的文件（这里用临时文件的 Uri）：内容和 core 直接导出同一批账逐字节一致；覆盖旧文件时不留尾巴。 */
@RunWith(AndroidJUnit4::class)
class ExportRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val db = inMemoryDb()
    private val zone = UiFixture.zone
    private val repo = ExportRepository(db, ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, zone)
    private val dec = DateRangeFilter(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), zone)

    @After
    fun close() = db.close()

    private fun r(id: Long, type: EntryType, parent: String, child: String, cents: Long, at: Long, tags: List<String> = emptyList()) =
        ExportRow(id, type, parent, child, cents, Currency.CNY, cents, 1_000_000, at, tags, "")

    /** F-DEC 里 12 月（上海时间）的 8 笔，分类名照默认分类手写。 */
    private val decRows = listOf(
        r(1, EntryType.EXPENSE, "餐饮", "三餐", 3000, 1_796_081_400_000),
        r(2, EntryType.EXPENSE, "餐饮", "", 2500, UiFixture.at(2026, 12, 1, 12, 0)),
        r(3, EntryType.EXPENSE, "交通", "打车", 2550, UiFixture.at(2026, 12, 3, 9, 0), listOf("旅行")),
        r(4, EntryType.EXPENSE, "居住", "房贷", 500000, UiFixture.at(2026, 12, 15, 10, 0)),
        r(5, EntryType.EXPENSE, "餐饮", "买菜做饭", 1999, UiFixture.at(2026, 12, 3, 18, 0), listOf("旅行", "日本")),
        r(6, EntryType.INCOME, "工资", "", 1200000, UiFixture.at(2026, 12, 10, 9, 0)),
        r(7, EntryType.INCOME, "副业", "", 30001, 1_798_732_799_999),
        r(10, EntryType.EXPENSE, "娱乐", "游戏", 4000, UiFixture.at(2026, 12, 20, 20, 0)),
    )

    // W8-12
    @Test
    fun `December export is byte-identical to the core export of the same entries`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val file = tmp.newFile("out.csv")
        val count = repo.export(Uri.fromFile(file), dec)
        val bytes = file.readBytes()
        assertArrayEquals(CsvExporter.export(decRows, zone), bytes)
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOfRange(0, 3))
        val text = String(bytes, Charsets.UTF_8)
        assertEquals(9, text.split("\r\n").dropLast(1).size)
        assertEquals("", text.split("\r\n").last())
        assertEquals(8, count)
    }

    // W8-12b
    @Test
    fun `exporting over a longer existing file leaves no old bytes behind`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val file = tmp.newFile("old.csv")
        file.writeBytes(ByteArray(100_000) { 'X'.code.toByte() })
        repo.export(Uri.fromFile(file), dec)
        val expected = CsvExporter.export(decRows, zone)
        assertEquals(expected.size.toLong(), file.length())
        assertArrayEquals(expected, file.readBytes())
    }

    @Test
    fun `no range exports every entry including the month edges`(): Unit = runBlocking {
        UiFixture.seedFDec(db)
        val file = tmp.newFile("all.csv")
        assertEquals(10, repo.export(Uri.fromFile(file), null))
        val lines = String(file.readBytes(), Charsets.UTF_8).split("\r\n").dropLast(1)
        assertEquals(11, lines.size)
        assertEquals("2026-11-30,23:59,支出,购物,日用品,1.00,人民币,,,,", lines[1])
        assertEquals("2027-01-01,00:00,支出,购物,日用品,7.77,人民币,,,,", lines[10])
    }

    @Test
    fun `foreign entry keeps its stored rate and original amount`(): Unit = runBlocking {
        val cat = db.category("数码电器").id
        EntryRepository(db).add(
            app.tally.core.entry.ValidEntry(
                EntryType.EXPENSE, 7480, Currency.USD, 1050, 7_123_400, cat, UiFixture.at(2026, 12, 5, 20, 15), "Apple, \"Store\"", setOf("日本", "旅行"),
            ),
        )
        val file = tmp.newFile("usd.csv")
        assertEquals(1, repo.export(Uri.fromFile(file), dec))
        val lines = String(file.readBytes(), Charsets.UTF_8).split("\r\n")
        assertEquals("2026-12-05,20:15,支出,购物,数码电器,74.80,美元,10.50,7.123400,旅行、日本,\"Apple, \"\"Store\"\"\"", lines[1])
    }
}
