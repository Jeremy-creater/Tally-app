package app.tally.data.invest

import android.content.ContentResolver
import android.net.Uri
import androidx.room.withTransaction
import app.tally.core.export.InvestCsvExporter
import app.tally.core.export.TradeCsvRow
import app.tally.data.TallyDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId

/**
 * 投资账本导出 CSV（D15）：读出本账本的全部历史（不选时间范围），查好组合、标的、市场的名字，
 * 交给 core 的 [InvestCsvExporter]，再写进用户选的位置。和收支导出一样用 "wt" 打开，不留旧内容的尾巴。
 */
class InvestExportRepository(private val db: TallyDatabase, private val resolver: ContentResolver, private val zone: ZoneId) {
    private val dao = db.investDao()

    /** 把全部交易写到 [uri]，返回导出了几笔。打不开文件时抛 [IOException]。 */
    suspend fun exportTrades(uri: Uri): Int {
        val rows = tradeRows()
        write(uri, InvestCsvExporter.trades(rows, zone))
        return rows.size
    }

    /** 把全部兑换记录写到 [uri]，返回导出了几条。打不开文件时抛 [IOException]。 */
    suspend fun exportExchanges(uri: Uri): Int {
        val list = dao.allExchanges().map { it.toCore() }
        write(uri, InvestCsvExporter.exchanges(list, zone))
        return list.size
    }

    /** 把全部资金记录写到 [uri]，返回导出了几条。打不开文件时抛 [IOException]。 */
    suspend fun exportCash(uri: Uri): Int {
        val list = dao.allCash().map { it.toCore() }
        write(uri, InvestCsvExporter.cash(list, zone))
        return list.size
    }

    /** 在一个事务里读，名字和交易是同一时刻的。外键保证每笔交易的标的、组合都在。 */
    private suspend fun tradeRows(): List<TradeCsvRow> = db.withTransaction {
        val portfolios = dao.portfolios().associateBy { it.id }
        val markets = dao.markets().associate { it.id to it.name }
        val securities = dao.allSecurities().associateBy { it.id }
        dao.allTrades().map { t ->
            val security = securities.getValue(t.securityId)
            val portfolio = portfolios.getValue(security.portfolioId)
            TradeCsvRow(
                id = t.id,
                occurredAt = t.occurredAt,
                type = t.type,
                portfolio = portfolio.name,
                security = security.name,
                code = security.code,
                market = security.marketId?.let { markets.getValue(it) },
                currency = portfolio.currency,
                qtyE8 = t.qtyE8,
                priceE8 = t.priceE8,
                grossMinor = t.gross,
                feeMinor = t.fee,
                note = t.note,
            )
        }
    }

    private suspend fun write(uri: Uri, bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
            out.use { it.write(bytes) }
        }
    }
}
