package app.tally.data.invest

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashKind
import app.tally.core.invest.Exchange
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.TradeType

/**
 * 投资账本的表：持仓相关的五张（第 7 版起）和兑换记录（第 8 版起）。每个账本库都有；收支账本里它们是空的。
 * 金额一律整数：数量 × 1e8（qtyE8），价格 × 1e8（priceE8），手续费和成交额是组合币种的最小单位（分）。
 * 时间是毫秒时间戳。
 */

/** 组合。目标占比以万分之一存（35% = 3500），不填为空。colorKey 是可选颜色（PRD F12-11），不选为空。 */
@Entity(tableName = "invest_portfolio")
data class InvestPortfolioEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val currency: InvestCurrency,
    val targetBp: Int?,
    val sortOrder: Int,
    val colorKey: String? = null,
)

/** 市场：标的上的可选标签。删掉市场只清掉标的上的标签（SET NULL）。 */
@Entity(tableName = "invest_market")
data class InvestMarketEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
)

/** 标的。有标的的组合不能删（RESTRICT）；代码可不填（为空）。 */
@Entity(
    tableName = "invest_security",
    foreignKeys = [
        ForeignKey(entity = InvestPortfolioEntity::class, parentColumns = ["id"], childColumns = ["portfolioId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = InvestMarketEntity::class, parentColumns = ["id"], childColumns = ["marketId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("portfolioId"), Index("marketId")],
)
data class InvestSecurityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val portfolioId: Long,
    val marketId: Long?,
    val name: String,
    val code: String?,
    val sortOrder: Int,
)

/** 一笔交易。删标的时它的交易跟着删（CASCADE）。按 (occurredAt, id) 重放，所以索引是 (securityId, occurredAt, id)。 */
@Entity(
    tableName = "invest_trade",
    foreignKeys = [
        ForeignKey(entity = InvestSecurityEntity::class, parentColumns = ["id"], childColumns = ["securityId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("securityId", "occurredAt", "id")],
)
data class InvestTradeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val securityId: Long,
    val type: TradeType,
    val occurredAt: Long,
    val qtyE8: Long,
    val priceE8: Long,
    val fee: Long,
    val gross: Long,
    @ColumnInfo(defaultValue = "") val note: String = "",
)

/**
 * 一笔货币兑换（第 8 版起）。换出金额 fromMinor 是“分”；换入金额 toE8 放大 1e8（第 9 版起，之前叫 toMinor、是“分”）；汇率不存，读的时候算。
 * 和持仓没有关系，所以没有外键。列名和备份格式里的 BackupExchange 一致。
 */
@Entity(tableName = "invest_exchange", indices = [Index("occurredAt", "id")])
data class InvestExchangeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val occurredAt: Long,
    val fromCurrency: InvestCurrency,
    val fromMinor: Long,
    val toCurrency: InvestCurrency,
    val toE8: Long,
    val channel: String,
    val note: String,
    /** 换出的钱来自账本外（第 10 版起；旧记录升级后是 1，不动现金）。 */
    @ColumnInfo(defaultValue = "1") val fromExternal: Boolean = true,
    /** 换入的钱去了账本外（第 10 版起；旧记录升级后是 1，不动现金）。 */
    @ColumnInfo(defaultValue = "1") val toExternal: Boolean = true,
) {
    fun toCore() = Exchange(id, occurredAt, fromCurrency, fromMinor, toCurrency, toE8, channel, note, fromExternal, toExternal)
}

/** 一条资金记录（第 10 版起）：转入、转出、期初资金。金额 amountE8 放大 1e8。和持仓没有关系，所以没有外键。 */
@Entity(tableName = "invest_cash", indices = [Index("occurredAt", "id")])
data class InvestCashEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val occurredAt: Long,
    val kind: CashKind,
    val currency: InvestCurrency,
    val amountE8: Long,
    val channel: String,
    val note: String,
) {
    fun toCore() = CashEntry(id, occurredAt, kind, currency, amountE8, channel, note)
}

/** 手动填的一次现价，记下填的时间；历史全部保留。删标的时跟着删（CASCADE）。 */
@Entity(
    tableName = "invest_price",
    foreignKeys = [
        ForeignKey(entity = InvestSecurityEntity::class, parentColumns = ["id"], childColumns = ["securityId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("securityId", "enteredAt")],
)
data class InvestPriceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val securityId: Long,
    val priceE8: Long,
    val enteredAt: Long,
)
