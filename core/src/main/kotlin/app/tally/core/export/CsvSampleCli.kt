package app.tally.core.export

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.system.exitProcess

/**
 * 命令行入口，给 Gradle 任务 `:core:writeCsvSample` 用：用假数据写一份样例 CSV，方便打开看列对不对。
 * 退出码：0 成功；2 参数错误或写不了文件。
 */
object CsvSampleCli {
    val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(2026, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun cny(id: Long, type: EntryType, parent: String, child: String, cents: Long, at: Long, tags: List<String> = emptyList(), note: String = "") =
        ExportRow(id, type, parent, child, cents, Currency.CNY, cents, 1_000_000, at, tags, note)

    /** 假数据：和测试用的 F-DEC 类似的 12 月账目，加一笔带标签和特殊字符备注的美元账、一笔 USDT 账。 */
    val rows: List<ExportRow> = listOf(
        cny(1, EntryType.EXPENSE, "餐饮", "三餐", 3000, at(12, 1, 7, 30), note = "早餐"),
        cny(2, EntryType.EXPENSE, "餐饮", "", 2500, at(12, 1, 12, 0)),
        cny(3, EntryType.EXPENSE, "交通", "打车", 2550, at(12, 3, 9, 0), listOf("旅行")),
        cny(4, EntryType.EXPENSE, "居住", "房贷", 500000, at(12, 15, 10, 0)),
        cny(5, EntryType.EXPENSE, "餐饮", "买菜做饭", 1999, at(12, 3, 18, 0), listOf("旅行", "日本"), "第一行\n第二行"),
        cny(6, EntryType.INCOME, "工资", "", 1200000, at(12, 10, 9, 0)),
        cny(7, EntryType.INCOME, "副业", "", 30001, at(12, 31, 23, 59)),
        cny(10, EntryType.EXPENSE, "娱乐", "游戏", 4000, at(12, 20, 20, 0), note = "=1+1"),
        ExportRow(11, EntryType.EXPENSE, "购物", "数码电器", 7480, Currency.USD, 1050, 7_123_400, at(12, 5, 20, 15), listOf("旅行", "日本"), "Apple, \"Store\""),
        ExportRow(12, EntryType.EXPENSE, "通讯订阅", "会员订阅", 14248, Currency.USDT, 2000, 7_123_900, at(12, 6, 8, 0)),
    )

    fun run(args: List<String>, out: Appendable): Int {
        if (args.size != 1) {
            out.appendLine("用法：CsvSampleCli <输出文件路径>")
            return 2
        }
        val file = File(args[0])
        return try {
            file.absoluteFile.parentFile?.mkdirs()
            file.writeBytes(CsvExporter.export(rows, zone))
            out.appendLine("样例 CSV 已写入：${file.path}")
            0
        } catch (e: java.io.IOException) {
            out.appendLine("写不了 ${file.path}：${e.message}")
            2
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(run(args.toList(), System.out))
    }
}
