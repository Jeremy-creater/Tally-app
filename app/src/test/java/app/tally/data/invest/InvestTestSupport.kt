package app.tally.data.invest

import app.tally.data.TallyDatabase
import java.math.BigInteger
import org.junit.Assert.fail

/**
 * 投资仓库测试共用（全部假数据）。读写一律用原始 SQL，不经过要测的仓库。
 */
val INVEST_TABLES = listOf("invest_portfolio", "invest_market", "invest_security", "invest_trade", "invest_price")

/** 一行行的字符串（列用 | 连接，null 写成 "null"）。 */
fun TallyDatabase.rawRows(sql: String, vararg args: Any?): List<String> =
    openHelper.writableDatabase.query(sql, args).use { c ->
        buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { c.getString(it) ?: "null" }) }
    }

fun TallyDatabase.rawLong(sql: String, vararg args: Any?): Long =
    openHelper.writableDatabase.query(sql, args).use { c -> c.moveToNext(); c.getLong(0) }

/** 五张投资表的全部行，加上 key 以 invest. 开头的 setting 行；排好序，用来比较“一点没变”。 */
fun investDump(db: TallyDatabase): List<String> =
    INVEST_TABLES.flatMap { t -> db.rawRows("SELECT * FROM $t").sorted().map { "$t: $it" } } +
        db.rawRows("SELECT `key`, value FROM setting WHERE `key` LIKE 'invest.%'").sorted().map { "setting: $it" }

/** 五张投资表一共多少行。 */
fun investRowCount(db: TallyDatabase): Long = INVEST_TABLES.sumOf { db.rawLong("SELECT COUNT(*) FROM $it") }

/** 直接插一笔买入（交易仓库在下一个工作项才有）。返回新行 id。 */
fun rawBuy(db: TallyDatabase, securityId: Long, qtyE8: Long = 10_000_000_000, priceE8: Long = 100_000_000, at: Long = 1_796_000_000_000L): Long {
    db.openHelper.writableDatabase.execSQL(
        "INSERT INTO invest_trade (securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note) VALUES (?, 'BUY', ?, ?, ?, 0, ?, '')",
        arrayOf<Any?>(securityId, at, qtyE8, priceE8, BigInteger.valueOf(qtyE8).multiply(BigInteger.valueOf(priceE8)).divide(BigInteger.TEN.pow(14)).toLong()),
    )
    return db.rawLong("SELECT MAX(id) FROM invest_trade")
}

/** 直接插一条现价记录。 */
fun rawPrice(db: TallyDatabase, securityId: Long, priceE8: Long = 100_000_000, at: Long = 1_796_000_000_000L) {
    db.openHelper.writableDatabase.execSQL(
        "INSERT INTO invest_price (securityId, priceE8, enteredAt) VALUES (?, ?, ?)",
        arrayOf<Any?>(securityId, priceE8, at),
    )
}

fun okId(result: PortfolioResult): Long {
    if (result !is PortfolioResult.Ok) fail("expected Ok, got $result")
    return (result as PortfolioResult.Ok).id
}

fun okId(result: MarketResult): Long {
    if (result !is MarketResult.Ok) fail("expected Ok, got $result")
    return (result as MarketResult.Ok).id
}

fun okId(result: SecurityResult): Long {
    if (result !is SecurityResult.Ok) fail("expected Ok, got $result")
    return (result as SecurityResult.Ok).id
}

/** 断言 [block] 被拒绝时（返回值等于 [expected]）库里一点没变。 */
suspend fun <T> assertRefusedUnchanged(db: TallyDatabase, expected: T, block: suspend () -> T) {
    val before = investDump(db)
    val result = block()
    org.junit.Assert.assertEquals(expected, result)
    org.junit.Assert.assertEquals("dump changed after refused $expected", before, investDump(db))
}
