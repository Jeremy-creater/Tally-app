package app.tally.data.invest

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import app.tally.core.invest.InvestCurrency
import kotlinx.coroutines.flow.Flow

/** 投资表的读写（组合、市场、标的、交易、现价、兑换）。检查规则不在这里，在 [InvestRepository]。 */
@Dao
interface InvestDao {
    // 组合
    @Query("SELECT * FROM invest_portfolio ORDER BY sortOrder, id")
    fun observePortfolios(): Flow<List<InvestPortfolioEntity>>

    @Query("SELECT * FROM invest_portfolio ORDER BY sortOrder, id")
    suspend fun portfolios(): List<InvestPortfolioEntity>

    @Query("SELECT * FROM invest_portfolio WHERE id = :id")
    suspend fun portfolio(id: Long): InvestPortfolioEntity?

    @Insert
    suspend fun insertPortfolio(portfolio: InvestPortfolioEntity): Long

    @Update
    suspend fun updatePortfolio(portfolio: InvestPortfolioEntity)

    @Query("UPDATE invest_portfolio SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun setPortfolioOrder(id: Long, sortOrder: Int)

    @Query("DELETE FROM invest_portfolio WHERE id = :id")
    suspend fun deletePortfolio(id: Long)

    /** 组合里任何一个标的有交易。 */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM invest_trade t JOIN invest_security s ON t.securityId = s.id " +
            "WHERE s.portfolioId = :portfolioId)",
    )
    suspend fun anyTradesIn(portfolioId: Long): Boolean

    // 市场
    @Query("SELECT * FROM invest_market ORDER BY id")
    fun observeMarkets(): Flow<List<InvestMarketEntity>>

    @Query("SELECT * FROM invest_market ORDER BY id")
    suspend fun markets(): List<InvestMarketEntity>

    @Insert
    suspend fun insertMarket(market: InvestMarketEntity): Long

    @Query("UPDATE invest_market SET name = :name WHERE id = :id")
    suspend fun renameMarket(id: Long, name: String)

    @Query("UPDATE invest_security SET marketId = NULL WHERE marketId = :marketId")
    suspend fun clearMarket(marketId: Long)

    @Query("DELETE FROM invest_market WHERE id = :id")
    suspend fun deleteMarket(id: Long)

    // 标的
    @Query("SELECT * FROM invest_security WHERE portfolioId = :portfolioId ORDER BY sortOrder, id")
    fun observeSecurities(portfolioId: Long): Flow<List<InvestSecurityEntity>>

    @Query("SELECT * FROM invest_security WHERE portfolioId = :portfolioId ORDER BY sortOrder, id")
    suspend fun securities(portfolioId: Long): List<InvestSecurityEntity>

    @Query("SELECT * FROM invest_security WHERE id = :id")
    suspend fun security(id: Long): InvestSecurityEntity?

    @Insert
    suspend fun insertSecurity(security: InvestSecurityEntity): Long

    @Update
    suspend fun updateSecurity(security: InvestSecurityEntity)

    @Query("UPDATE invest_security SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun setSecurityOrder(id: Long, sortOrder: Int)

    @Query("DELETE FROM invest_security WHERE id = :id")
    suspend fun deleteSecurity(id: Long)

    @Query("SELECT COUNT(*) FROM invest_trade WHERE securityId = :securityId")
    suspend fun tradeCount(securityId: Long): Int

    @Query("SELECT COUNT(*) FROM invest_price WHERE securityId = :securityId")
    suspend fun priceCount(securityId: Long): Int

    @Query("DELETE FROM invest_trade WHERE securityId = :securityId")
    suspend fun deleteTradesOf(securityId: Long)

    @Query("DELETE FROM invest_price WHERE securityId = :securityId")
    suspend fun deletePricesOf(securityId: Long)

    // 交易
    @Query("SELECT * FROM invest_trade WHERE id = :id")
    suspend fun trade(id: Long): InvestTradeEntity?

    @Query("SELECT * FROM invest_trade WHERE securityId IN (:securityIds) ORDER BY occurredAt, id")
    suspend fun tradesOf(securityIds: List<Long>): List<InvestTradeEntity>

    @Query("SELECT COUNT(*) FROM invest_trade WHERE securityId = :securityId AND type = 'OPENING' AND occurredAt > :time AND id != :excludeId")
    suspend fun openingCountAfter(securityId: Long, time: Long, excludeId: Long): Int

    @Query("SELECT * FROM invest_trade ORDER BY occurredAt, id")
    suspend fun allTrades(): List<InvestTradeEntity>

    @Insert
    suspend fun insertTrade(trade: InvestTradeEntity): Long

    @Update
    suspend fun updateTrade(trade: InvestTradeEntity)

    @Query("DELETE FROM invest_trade WHERE id = :id")
    suspend fun deleteTrade(id: Long)

    /** 标的所在组合的币种；没有这个标的时是 null。 */
    @Query("SELECT p.currency FROM invest_security s JOIN invest_portfolio p ON p.id = s.portfolioId WHERE s.id = :securityId")
    suspend fun currencyOfSecurity(securityId: Long): InvestCurrency?

    @Query("SELECT * FROM invest_security ORDER BY sortOrder, id")
    suspend fun allSecurities(): List<InvestSecurityEntity>

    // 现价
    @Insert
    suspend fun insertPrice(price: InvestPriceEntity): Long

    @Query("SELECT * FROM invest_price ORDER BY enteredAt, id")
    suspend fun allPrices(): List<InvestPriceEntity>

    // 兑换
    @Query("SELECT * FROM invest_exchange WHERE id = :id")
    suspend fun exchange(id: Long): InvestExchangeEntity?

    @Query("SELECT * FROM invest_exchange ORDER BY occurredAt, id")
    suspend fun allExchanges(): List<InvestExchangeEntity>

    @Insert
    suspend fun insertExchange(exchange: InvestExchangeEntity): Long

    @Update
    suspend fun updateExchange(exchange: InvestExchangeEntity)


    @Query("DELETE FROM invest_exchange WHERE id = :id")
    suspend fun deleteExchange(id: Long)

    // 资金
    @Query("SELECT * FROM invest_cash WHERE id = :id")
    suspend fun cashEntry(id: Long): InvestCashEntity?

    @Query("SELECT * FROM invest_cash ORDER BY occurredAt, id")
    suspend fun allCash(): List<InvestCashEntity>

    @Insert
    suspend fun insertCash(entry: InvestCashEntity): Long

    @Update
    suspend fun updateCash(entry: InvestCashEntity)

    @Query("DELETE FROM invest_cash WHERE id = :id")
    suspend fun deleteCash(id: Long)

    @Query("DELETE FROM invest_cash")
    suspend fun deleteAllCash()

    // 清空（DELETE 不重置自增序号）
    @Query("DELETE FROM invest_trade")
    suspend fun deleteAllTrades()

    @Query("DELETE FROM invest_price")
    suspend fun deleteAllPrices()

    @Query("DELETE FROM invest_security")
    suspend fun deleteAllSecurities()

    @Query("DELETE FROM invest_exchange")
    suspend fun deleteAllExchanges()
}
