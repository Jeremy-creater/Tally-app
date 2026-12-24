package app.tally.data.invest

import app.tally.core.invest.ReplayResult
import app.tally.core.invest.PositionReplay
import app.tally.core.invest.Trade
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeType
import app.tally.data.TallyDatabase
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * 交易仓库测试共用（WI-10，全部假数据）。时间按上海时区；读库一律用原始 SQL，不经过要测的仓库。
 */
val INVEST_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** "2026-01-15 10:00"（上海时间）→ 毫秒时间戳。 */
fun at(text: String): Long = LocalDateTime.parse(text.replace(' ', 'T')).atZone(INVEST_ZONE).toInstant().toEpochMilli()

/** 1 个单位的数量（× 1e8）。 */
const val ONE_E8 = 100_000_000L

/** 界面上填的一笔。 */
fun draft(type: TradeType, securityId: Long?, qty: String, price: String, fee: String = "0", time: String, gross: String = "") =
    TradeDraft(type, securityId, qty, price, fee, at(time), gross = gross)

fun savedId(result: TradeResult): Long {
    if (result !is TradeResult.Saved) fail("expected Saved, got $result")
    return (result as TradeResult.Saved).id
}

fun priceId(result: PriceResult): Long {
    if (result !is PriceResult.Ok) fail("expected Ok, got $result")
    return (result as PriceResult.Ok).id
}

/** 交易表的原始列：id|securityId|type|occurredAt|qtyE8|priceE8|fee|gross|note，按 id。 */
fun tradeRows(db: TallyDatabase): List<String> =
    db.rawRows("SELECT id, securityId, type, occurredAt, qtyE8, priceE8, fee, gross, note FROM invest_trade ORDER BY id")

/** 一笔交易的原始列（不含 id、securityId、note）：type|occurredAt|qtyE8|priceE8|fee|gross。 */
fun tradeRow(db: TallyDatabase, id: Long): String =
    db.rawRows("SELECT type, occurredAt, qtyE8, priceE8, fee, gross FROM invest_trade WHERE id = ?", id).single()

/** 直接从库里读出标的 [securityId] 的交易（原始 SQL），换成 core 的 [Trade]。 */
fun storedTrades(db: TallyDatabase, securityId: Long): List<Trade> =
    db.rawRows("SELECT id, securityId, type, occurredAt, qtyE8, priceE8, fee, gross FROM invest_trade WHERE securityId = ?", securityId)
        .map { row ->
            val c = row.split('|')
            Trade(c[0].toLong(), c[1].toLong(), TradeType.valueOf(c[2]), c[3].toLong(), c[4].toLong(), c[5].toLong(), c[6].toLong(), c[7].toLong())
        }

/** 库里存的交易必须能重放（没有卖超的状态被存下来）。 */
fun assertStoredReplays(db: TallyDatabase, securityId: Long, label: String) {
    val r = PositionReplay.of(storedTrades(db, securityId))
    assertTrue("$label: stored rows of $securityId do not replay: $r", r is ReplayResult.Ok)
}

/** 把本位币写进设置（像 hub 新建投资账本时那样）。 */
fun setBase(db: TallyDatabase, code: String) {
    db.openHelper.writableDatabase.execSQL(
        "INSERT OR REPLACE INTO setting (`key`, value) VALUES ('invest.baseCurrency', ?)",
        arrayOf<Any?>(code),
    )
}

/** setting 表里 key 为 [key] 的值，没有为 null。 */
fun settingValue(db: TallyDatabase, key: String): String? =
    db.rawRows("SELECT value FROM setting WHERE `key` = ?", key).singleOrNull()
