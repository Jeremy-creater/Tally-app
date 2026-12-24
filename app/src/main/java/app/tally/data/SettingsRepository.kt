package app.tally.data

import app.tally.core.entry.EntryType
import app.tally.core.money.Currency
import app.tally.core.money.RateParser
import app.tally.core.money.RateTable

/**
 * 键值设置（表 `setting`）里和记账有关的部分。值都存成文本。
 *
 * 用到的键（备份、清空、应用锁等功能依赖这些名字，改名要写升级脚本）：
 * - `rate.USD`、`rate.USDT`、`rate.USDC`：汇率，“乘以 1,000,000 后的整数”的十进制文本，如 7.1234 存 `"7123400"`。
 *   USDT、USDC 没有这一行表示跟随美元；人民币不存（固定 1_000_000）。
 * - `lastCategory.EXPENSE`、`lastCategory.INCOME`：该类型上次新记一笔时用的分类 id（十进制文本）。
 *   改已有的账不更新它。
 * - `lock.*`：留给应用锁，这里不碰。
 *
 * 读到无法解析或超出范围的值时当作没设置。
 */
class SettingsRepository(private val db: TallyDatabase) {
    private val dao get() = db.settingDao()

    suspend fun rateTable(): RateTable = RateTable(
        usd = readRate(Currency.USD),
        usdt = readRate(Currency.USDT),
        usdc = readRate(Currency.USDC),
    )

    /** 设置汇率；micros 为 null 表示清除（USDT/USDC 回到跟随美元）。人民币不能设。 */
    suspend fun setRate(currency: Currency, micros: Long?) {
        require(currency != Currency.CNY) { "CNY rate is fixed" }
        if (micros == null) {
            dao.delete(rateKey(currency))
        } else {
            require(micros in 1..RateParser.MAX_MICROS) { "rate out of range: $micros" }
            dao.put(rateKey(currency), micros.toString())
        }
    }

    suspend fun lastUsedCategory(type: EntryType): Long? = dao.get(lastCategoryKey(type))?.toLongOrNull()

    suspend fun lastUsedCategories(): Map<EntryType, Long?> = EntryType.entries.associateWith { lastUsedCategory(it) }

    suspend fun setLastUsedCategory(type: EntryType, categoryId: Long) = dao.put(lastCategoryKey(type), categoryId.toString())

    private suspend fun readRate(currency: Currency): Long? =
        dao.get(rateKey(currency))?.toLongOrNull()?.takeIf { it in 1..RateParser.MAX_MICROS }

    companion object {
        fun rateKey(currency: Currency): String = "rate.${currency.name}"
        fun lastCategoryKey(type: EntryType): String = "lastCategory.${type.name}"
    }
}
