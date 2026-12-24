package app.tally.core.backup

import app.tally.core.invest.CashKind
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import kotlinx.serialization.Serializable

/*
 * 整机备份文件的内容（格式第 8 版起的结构：全部账本；第 10 版起投资交易可以是现金分红）。字段名就是文件里的键名：改名等于换格式。
 * 除 magic、formatVersion 外都没有默认值：文件里缺任何一个键都算损坏，绝不当成空的。
 * 不含应用锁、自动记账开关、通知原文、处理过的通知身份：那些只属于这台手机。
 */

/** 投资账本的一个组合。[currency] 是币种代码，认不认得由校验器说。 */
@Serializable
data class BackupPortfolio(
    val id: Long,
    val name: String,
    val currency: String,
    val targetBp: Int?,
    val sortOrder: Int,
    val colorKey: String?,
)

@Serializable
data class BackupMarket(val id: Long, val name: String)

@Serializable
data class BackupSecurity(
    val id: Long,
    val portfolioId: Long,
    val marketId: Long?,
    val name: String,
    val code: String?,
    val sortOrder: Int,
)

/** 一笔交易，数据库这一行的全部列。 */
@Serializable
data class BackupTrade(
    val id: Long,
    val securityId: Long,
    val type: TradeType,
    val occurredAt: Long,
    val qtyE8: Long,
    val priceE8: Long,
    val fee: Long,
    val gross: Long,
    val note: String,
)

@Serializable
data class BackupPrice(val id: Long, val securityId: Long, val priceE8: Long, val enteredAt: Long)

@Serializable
data class BackupExchange(
    val id: Long,
    val occurredAt: Long,
    val fromCurrency: String,
    val fromMinor: Long,
    val toCurrency: String,
    val toE8: Long,
    val channel: String,
    val note: String,
    /** 换出的钱来自账本外（第 8 版起；旧文件读入时是 true）。 */
    val fromExternal: Boolean,
    /** 换入的钱去了账本外（第 8 版起；旧文件读入时是 true）。 */
    val toExternal: Boolean,
)

/** 一条资金记录（第 8 版起）：金额放大 1e8。 */
@Serializable
data class BackupCash(
    val id: Long,
    val occurredAt: Long,
    val kind: CashKind,
    val currency: String,
    val amountE8: Long,
    val channel: String,
    val note: String,
)

/** 一本投资账本的全部内容。 */
@Serializable
data class InvestBackup(
    val portfolios: List<BackupPortfolio>,
    val markets: List<BackupMarket>,
    val securities: List<BackupSecurity>,
    val trades: List<BackupTrade>,
    val prices: List<BackupPrice>,
    val exchanges: List<BackupExchange>,
    val cash: List<BackupCash>,
    val settings: Map<String, String>,
)

/** 一本账本。收支账本只有 [cashbook]（第 5 版的内容原样嵌进来），投资账本只有 [invest]。 */
@Serializable
data class BackupLedger(
    val id: Long,
    val name: String,
    val type: LedgerType,
    val color: String,
    val icon: String,
    val cashbook: BackupSnapshot?,
    val invest: InvestBackup?,
)

/** 整机备份。[ledgers] 的先后就是账本的排列顺序；[targetLedgerId] 是自动记账记到哪本，没有收支账本时为 null。 */
@Serializable
data class AppBackup(
    val magic: String = BackupSnapshot.MAGIC,
    val formatVersion: Int = FORMAT_VERSION,
    val createdAt: Long,
    val ledgers: List<BackupLedger>,
    val lastUsedLedgerId: Long,
    val targetLedgerId: Long?,
) {
    companion object {
        const val FORMAT_VERSION = 10
    }
}
