package app.tally.data.invest

import androidx.room.withTransaction
import app.tally.core.invest.BaseCurrencySwitch
import app.tally.core.invest.BaseSwitchPreview
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashResult
import app.tally.core.invest.CashValidator
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.ExchangeResult
import app.tally.core.invest.ExchangeValidator
import app.tally.core.invest.FeeParser
import app.tally.core.invest.HoldingMetrics
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestInputError
import app.tally.core.invest.InvestNameResult
import app.tally.core.invest.InvestRates
import app.tally.core.invest.MarketName
import app.tally.core.invest.PortfolioCurrencyChangeResult
import app.tally.core.invest.PortfolioDeleteResult
import app.tally.core.invest.PortfolioRef
import app.tally.core.invest.PortfolioRules
import app.tally.core.invest.PortfolioTargetResult
import app.tally.core.invest.PositionReplay
import app.tally.core.invest.PriceEntry
import app.tally.core.invest.PriceParser
import app.tally.core.invest.PriceSource
import app.tally.core.invest.PriceToSave
import app.tally.core.invest.RateChange
import app.tally.core.invest.ReplayResult
import app.tally.core.invest.SecurityCodeResult
import app.tally.core.invest.SecurityKey
import app.tally.core.invest.SecurityMoveResult
import app.tally.core.invest.SecurityNameResult
import app.tally.core.invest.SecurityRules
import app.tally.core.invest.SellExceedsHolding
import app.tally.core.invest.scan.BatchTrade
import app.tally.core.invest.scan.FeeInput
import app.tally.core.invest.scan.ScanDefaults
import app.tally.core.invest.scan.ScanDefaultsCodec
import app.tally.core.invest.scan.ScanLibrary
import app.tally.core.invest.scan.ScanSecurity
import app.tally.core.invest.scan.SecurityPick
import app.tally.core.invest.Trade
import app.tally.core.invest.SwitchPlan
import app.tally.core.invest.TradeChange
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeDraftResult
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeEditResult
import app.tally.core.invest.TradeEdits
import app.tally.core.invest.TradePreview
import app.tally.core.invest.TradeType
import app.tally.core.money.RateParser
import app.tally.data.TallyDatabase
import app.tally.ledger.LedgerHub.Companion.KEY_BASE_CURRENCY
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * 一本投资账本的组合、市场、标的（PRD F12-11）。
 * 每次写都在一个事务里“读 → 按 WI-7 的规则检查 → 写”，所以同时有两处写也不会出现重名或排序跳号；
 * 被拒绝时什么都不写。组合和组合内标的的排序号始终是 0..n-1。
 * 传入不存在的 id 是调用方的错，抛 [IllegalArgumentException]。
 */
class InvestRepository(
    private val db: TallyDatabase,
    private val clock: () -> Long,
    private val computeDispatcher: CoroutineDispatcher,
) {
    private val dao = db.investDao()
    private val settings = db.settingDao()

    // ---------- 组合 ----------

    /** 全部组合，按排序。每次写完都会发出新的列表。 */
    fun portfolios(): Flow<List<InvestPortfolioEntity>> = dao.observePortfolios().distinctUntilChanged()

    /** 新建组合，排在最后。[targetPercent] 是整数百分比 0～100，不填为 null。[scan] 为 null = 不动默认值。 */
    suspend fun createPortfolio(
        name: String,
        currency: InvestCurrency,
        targetPercent: Int? = null,
        colorKey: String? = null,
        scan: ScanDefaultsInput? = null,
    ): PortfolioResult = db.withTransaction {
        val all = dao.portfolios()
        val checkedName = when (val r = PortfolioRules.name(name, all.associate { it.id to it.name })) {
            is InvestNameResult.Ok -> r.name
            else -> return@withTransaction r.toPortfolioRefusal()
        }
        val targetBp = when (val t = PortfolioRules.target(targetPercent)) {
            is PortfolioTargetResult.Ok -> t.targetBp
            PortfolioTargetResult.OutOfRange -> return@withTransaction PortfolioResult.OutOfRange
        }
        val defaults = when (val f = scan?.parse()) {
            is ScanParsed.Rejected -> return@withTransaction PortfolioResult.BadFee(f.error)
            is ScanParsed.Ok -> f.defaults
            null -> null
        }
        val id = dao.insertPortfolio(
            InvestPortfolioEntity(name = checkedName, currency = currency, targetBp = targetBp, sortOrder = all.size, colorKey = colorKey),
        )
        if (defaults != null) writeScanDefaults(id, defaults)
        PortfolioResult.Ok(id)
    }

    private sealed interface ScanParsed {
        data class Ok(val defaults: ScanDefaults) : ScanParsed
        data class Rejected(val error: InvestInputError) : ScanParsed
    }

    private fun ScanDefaultsInput.parse(): ScanParsed = when (val f = ScanDefaultsCodec.parseFeeInput(feeText)) {
        is FeeInput.Ok -> ScanParsed.Ok(ScanDefaults(f.feeMinor, time))
        is FeeInput.Rejected -> ScanParsed.Rejected(f.error)
    }

    /**
     * 组合编辑页的“保存”：名字、币种、目标、颜色一起改。依次检查名字、目标占比、币种（有交易时不能改），
     * 任何一项不行就什么都不改。[scan]（图片识别默认值，F20-23）为 null = 默认值不动。
     */
    suspend fun updatePortfolio(
        id: Long,
        name: String,
        currency: InvestCurrency,
        targetPercent: Int?,
        colorKey: String?,
        scan: ScanDefaultsInput? = null,
    ): PortfolioResult = db.withTransaction {
        val all = dao.portfolios()
        val current = requireNotNull(all.firstOrNull { it.id == id }) { "no portfolio $id" }
        val checkedName = when (val r = PortfolioRules.name(name, all.associate { it.id to it.name }, id)) {
            is InvestNameResult.Ok -> r.name
            else -> return@withTransaction r.toPortfolioRefusal()
        }
        val targetBp = when (val t = PortfolioRules.target(targetPercent)) {
            is PortfolioTargetResult.Ok -> t.targetBp
            PortfolioTargetResult.OutOfRange -> return@withTransaction PortfolioResult.OutOfRange
        }
        if (currencyBlocked(current, currency)) return@withTransaction PortfolioResult.HasTrades
        val defaults = when (val f = scan?.parse()) {
            is ScanParsed.Rejected -> return@withTransaction PortfolioResult.BadFee(f.error)
            is ScanParsed.Ok -> f.defaults
            null -> null
        }
        dao.updatePortfolio(current.copy(name = checkedName, currency = currency, targetBp = targetBp, colorKey = colorKey))
        if (defaults != null) writeScanDefaults(id, defaults)
        PortfolioResult.Ok(id)
    }

    /** 只改名字（其他不变）。 */
    suspend fun renamePortfolio(id: Long, name: String): PortfolioResult = db.withTransaction {
        val all = dao.portfolios()
        val current = requireNotNull(all.firstOrNull { it.id == id }) { "no portfolio $id" }
        when (val r = PortfolioRules.name(name, all.associate { it.id to it.name }, id)) {
            is InvestNameResult.Ok -> {
                dao.updatePortfolio(current.copy(name = r.name))
                PortfolioResult.Ok(id)
            }
            else -> r.toPortfolioRefusal()
        }
    }

    /** 只改币种：组合里任何一个标的有交易就不能改（币种不变总是可以）。 */
    suspend fun setPortfolioCurrency(id: Long, currency: InvestCurrency): PortfolioResult = db.withTransaction {
        val p = portfolio(id)
        if (currencyBlocked(p, currency)) return@withTransaction PortfolioResult.HasTrades
        dao.updatePortfolio(p.copy(currency = currency))
        PortfolioResult.Ok(id)
    }

    /** 把组合挪到第 [toIndex] 位（超出范围时放到头或尾），其余依次顺延，排序号重排成 0..n-1。 */
    suspend fun movePortfolio(id: Long, toIndex: Int) {
        db.withTransaction {
            val all = dao.portfolios().toMutableList()
            val moving = requireNotNull(all.firstOrNull { it.id == id }) { "no portfolio $id" }
            all.remove(moving)
            all.add(toIndex.coerceIn(0, all.size), moving)
            renumberPortfolios(all)
        }
    }

    /** 删组合：只有空组合（没有标的）能删；删后排序号补齐。 */
    suspend fun deletePortfolio(id: Long): PortfolioResult = db.withTransaction {
        portfolio(id)
        when (val r = PortfolioRules.delete(dao.securities(id).size)) {
            is PortfolioDeleteResult.NotEmpty -> PortfolioResult.NotEmpty(r.securityCount)
            PortfolioDeleteResult.Ok -> {
                dao.deletePortfolio(id)
                writeScanDefaults(id, ScanDefaults())
                renumberPortfolios(dao.portfolios())
                PortfolioResult.Ok(id)
            }
        }
    }

    private suspend fun portfolio(id: Long): InvestPortfolioEntity = requireNotNull(dao.portfolio(id)) { "no portfolio $id" }

    private suspend fun currencyBlocked(p: InvestPortfolioEntity, to: InvestCurrency): Boolean =
        PortfolioRules.currencyChange(p.currency, to, dao.anyTradesIn(p.id)) ==
            PortfolioCurrencyChangeResult.HasTrades

    private suspend fun renumberPortfolios(ordered: List<InvestPortfolioEntity>) {
        ordered.forEachIndexed { i, p -> if (p.sortOrder != i) dao.setPortfolioOrder(p.id, i) }
    }

    // ---------- 图片识别默认值（F20-23） ----------

    /** 组合的默认值；没填或库里的值读不懂的那项是 null。 */
    suspend fun scanDefaults(portfolioId: Long): ScanDefaults = db.withTransaction {
        portfolio(portfolioId)
        readScanDefaults(portfolioId)
    }

    /** 整个换成 [defaults]（null = 清掉那项）。手续费超范围时什么都不写。 */
    suspend fun setScanDefaults(portfolioId: Long, defaults: ScanDefaults): PortfolioResult = db.withTransaction {
        portfolio(portfolioId)
        val fee = defaults.feeMinor
        if (fee != null && fee < 0) return@withTransaction PortfolioResult.BadFee(InvestInputError.Negative)
        if (fee != null && fee > FeeParser.MAX_MINOR) return@withTransaction PortfolioResult.BadFee(InvestInputError.OverCap)
        writeScanDefaults(portfolioId, defaults)
        PortfolioResult.Ok(portfolioId)
    }

    /** 以下三个都要在事务里调。 */
    private suspend fun readScanDefaults(portfolioId: Long) = ScanDefaults(
        ScanDefaultsCodec.decodeFee(settings.get(feeKey(portfolioId))),
        ScanDefaultsCodec.decodeTime(settings.get(timeKey(portfolioId))),
    )

    /** 缺键 = 没填，清掉就是删键。 */
    private suspend fun writeScanDefaults(portfolioId: Long, defaults: ScanDefaults) {
        put(feeKey(portfolioId), defaults.feeMinor?.let(ScanDefaultsCodec::encodeFee))
        put(timeKey(portfolioId), defaults.time?.let(ScanDefaultsCodec::encodeTime))
    }

    private suspend fun put(key: String, value: String?) {
        if (value == null) settings.delete(key) else settings.put(key, value)
    }

    // ---------- 市场 ----------

    /** 全部市场，按新建顺序。 */
    fun markets(): Flow<List<InvestMarketEntity>> = dao.observeMarkets().distinctUntilChanged()

    suspend fun createMarket(name: String): MarketResult = db.withTransaction {
        when (val r = MarketName.validate(name, dao.markets().associate { it.id to it.name })) {
            is InvestNameResult.Ok -> MarketResult.Ok(dao.insertMarket(InvestMarketEntity(name = r.name)))
            else -> r.toMarketRefusal()
        }
    }

    suspend fun renameMarket(id: Long, name: String): MarketResult = db.withTransaction {
        val all = dao.markets()
        require(all.any { it.id == id }) { "no market $id" }
        when (val r = MarketName.validate(name, all.associate { it.id to it.name }, id)) {
            is InvestNameResult.Ok -> {
                dao.renameMarket(id, r.name)
                MarketResult.Ok(id)
            }
            else -> r.toMarketRefusal()
        }
    }

    /** 删市场：用它的标的都还在，只是不再标这个市场。 */
    suspend fun deleteMarket(id: Long) {
        db.withTransaction {
            dao.clearMarket(id)
            dao.deleteMarket(id)
        }
    }

    // ---------- 标的 ----------

    /** 组合 [portfolioId] 里的标的，按排序。 */
    fun securities(portfolioId: Long): Flow<List<InvestSecurityEntity>> = dao.observeSecurities(portfolioId).distinctUntilChanged()

    /** 新建标的，排在组合最后。名称必填，代码可空（[code] 为空白时存 null）。 */
    suspend fun createSecurity(portfolioId: Long, name: String, code: String = "", marketId: Long? = null): SecurityResult =
        db.withTransaction {
            portfolio(portfolioId)
            val siblings = dao.securities(portfolioId)
            when (val checked = checkSecurity(name, code, siblings.map { it.key() }, null)) {
                is Checked.Refused -> checked.result
                is Checked.Valid -> SecurityResult.Ok(
                    dao.insertSecurity(
                        InvestSecurityEntity(
                            portfolioId = portfolioId,
                            marketId = marketId,
                            name = checked.name,
                            code = checked.code,
                            sortOrder = siblings.size,
                        ),
                    ),
                )
            }
        }

    /** 改标的的名称、代码、市场（改成自己原来的名字或代码、换大小写都可以）。 */
    suspend fun updateSecurity(id: Long, name: String, code: String, marketId: Long?): SecurityResult = db.withTransaction {
        val s = security(id)
        when (val checked = checkSecurity(name, code, dao.securities(s.portfolioId).map { it.key() }, id)) {
            is Checked.Refused -> checked.result
            is Checked.Valid -> {
                dao.updateSecurity(s.copy(name = checked.name, code = checked.code, marketId = marketId))
                SecurityResult.Ok(id)
            }
        }
    }

    /**
     * 把标的移到组合 [toPortfolioId]（D10），交易和现价跟着走（它们挂在标的上，不用改）。
     * 有交易时只能移到同币种的组合；目标组合里同名或同代码的不行。移过去排在最后，原组合的排序补齐。
     */
    suspend fun moveSecurity(id: Long, toPortfolioId: Long): SecurityMoveResult = db.withTransaction {
        val s = security(id)
        val from = portfolio(s.portfolioId)
        val to = portfolio(toPortfolioId)
        val targets = dao.securities(toPortfolioId)
        val result = SecurityRules.move(
            security = s.key(),
            hasTrades = dao.tradeCount(id) > 0,
            from = PortfolioRef(from.id, from.currency),
            to = PortfolioRef(to.id, to.currency),
            targetSecurities = targets.map { it.key() },
        )
        if (result == SecurityMoveResult.Ok && from.id != to.id) {
            dao.updateSecurity(s.copy(portfolioId = to.id, sortOrder = targets.size))
            renumberSecurities(dao.securities(from.id))
        }
        result
    }

    /**
     * 改标的页的“保存”：名称、代码、市场、所属组合在一个事务里一起改，任何一项不行就什么都不改。
     * 换组合时名称、代码只跟目标组合里的标的查重（规则同 [moveSecurity]），排在最后，原组合的排序补齐。
     */
    suspend fun editSecurity(id: Long, name: String, code: String, marketId: Long?, toPortfolioId: Long): SecurityEditResult =
        db.withTransaction {
            val s = security(id)
            val from = portfolio(s.portfolioId)
            val to = portfolio(toPortfolioId)
            val moving = from.id != to.id
            val targets = dao.securities(to.id)
            val checked = when (val c = checkSecurity(name, code, if (moving) emptyList() else targets.map { it.key() }, id)) {
                is Checked.Refused -> return@withTransaction SecurityEditResult.Refused(c.result)
                is Checked.Valid -> c
            }
            if (moving) {
                val move = SecurityRules.move(
                    security = SecurityKey(id, checked.name, checked.code),
                    hasTrades = dao.tradeCount(id) > 0,
                    from = PortfolioRef(from.id, from.currency),
                    to = PortfolioRef(to.id, to.currency),
                    targetSecurities = targets.map { it.key() },
                )
                if (move != SecurityMoveResult.Ok) return@withTransaction SecurityEditResult.Blocked(move)
            }
            dao.updateSecurity(
                s.copy(
                    portfolioId = to.id,
                    marketId = marketId,
                    name = checked.name,
                    code = checked.code,
                    sortOrder = if (moving) targets.size else s.sortOrder,
                ),
            )
            if (moving) renumberSecurities(dao.securities(from.id))
            SecurityEditResult.Ok
        }

    /** 删标的前要确认的数目：它有几笔交易、几条现价记录。 */
    suspend fun deleteCounts(id: Long): SecurityCounts = db.withTransaction {
        security(id)
        SecurityCounts(dao.tradeCount(id), dao.priceCount(id))
    }

    /** 删标的，连同它的全部交易、现价记录和记住的识别对应关系（别的标的不受影响）；返回删掉的交易和现价条数。组合里的排序补齐。 */
    suspend fun deleteSecurity(id: Long): SecurityCounts = db.withTransaction {
        val s = security(id)
        val counts = SecurityCounts(dao.tradeCount(id), dao.priceCount(id))
        dao.deleteTradesOf(id)
        dao.deletePricesOf(id)
        dao.deleteSecurity(id)
        aliases().filter { it.second == id.toString() }.forEach { settings.delete(it.first) }
        renumberSecurities(dao.securities(s.portfolioId))
        counts
    }

    private suspend fun security(id: Long): InvestSecurityEntity = requireNotNull(dao.security(id)) { "no security $id" }

    private suspend fun renumberSecurities(ordered: List<InvestSecurityEntity>) {
        ordered.forEachIndexed { i, s -> if (s.sortOrder != i) dao.setSecurityOrder(s.id, i) }
    }

    // ---------- 交易 ----------

    /**
     * 记一笔（F12-3、F12-9）。先查填的内容（[TradeDraftValidator]，不合格 → [TradeResult.Invalid]），
     * 再在一个事务里：读这个标的现在的全部交易 → 用账本时钟查时间和卖超（[TradeEdits.check]）→ 写入，
     * 存下算好的成交额（分红的价格、手续费、成交额都是 0）。检查和写入在同一个事务里，
     * 所以同时有两处写，也不会存下卖超的状态（L10）。
     */
    suspend fun saveTrade(draft: TradeDraft): TradeResult = writeTrade(null, draft)

    /**
     * 改一笔：类型、时间、数量、价格、手续费、标的都可以改（L1）；只能改到同币种组合里的标的（L2）。
     * 原标的和新标的都重放检查，不行就什么都不改。备注为 null 时保持原样。没有这笔交易抛 [IllegalArgumentException]。
     */
    suspend fun updateTrade(id: Long, draft: TradeDraft): TradeResult = writeTrade(id, draft)

    /** 删一笔：删掉后这个标的后面的卖出仍不能超过持仓，否则拒绝。没有这笔交易抛 [IllegalArgumentException]。 */
    suspend fun deleteTrade(id: Long): TradeResult = db.withTransaction {
        val old = requireNotNull(dao.trade(id)) { "no trade $id" }
        val current = dao.tradesOf(listOf(old.securityId)).map { it.toCore() }
        val securities = mapOf(old.securityId to currencyOf(old.securityId))
        when (val r = TradeEdits.check(current, TradeChange.Delete(id), clock(), securities)) {
            TradeEditResult.Ok -> {
                dao.deleteTrade(id)
                TradeResult.Deleted(id)
            }
            else -> TradeResult.Refused(r)
        }
    }

    /** 软提醒：标的 [securityId] 有没有时间严格晚于 [time] 的期初持仓（[excludeId] 那一条不算，改期初自己时用）。 */
    suspend fun hasLaterOpening(securityId: Long, time: Long, excludeId: Long? = null): Boolean =
        dao.openingCountAfter(securityId, time, excludeId ?: 0L) > 0

    /** 读一笔交易（改交易页用，带备注）；没有时是 null。 */
    suspend fun trade(id: Long): InvestTradeEntity? = dao.trade(id)

    /** 上次记新交易用的组合（设置 `invest.lastPortfolioId`）；没记过是 null。组合可能已经删了。 */
    suspend fun lastPortfolioId(): Long? = settings.get(KEY_LAST_PORTFOLIO)?.toLongOrNull()

    suspend fun rememberPortfolio(id: Long) {
        settings.put(KEY_LAST_PORTFOLIO, id.toString())
    }

    private suspend fun writeTrade(id: Long?, draft: TradeDraft): TradeResult {
        // The time is checked against the clock inside the transaction (TradeEdits), not here.
        val v = when (val r = TradeDraftValidator.validate(draft, now = Long.MAX_VALUE)) {
            is TradeDraftResult.Invalid -> return TradeResult.Invalid(r.errors)
            is TradeDraftResult.Valid -> r
        }
        return db.withTransaction {
            val old = id?.let { requireNotNull(dao.trade(it)) { "no trade $it" } }
            val affected = listOfNotNull(old?.securityId, v.securityId).distinct()
            val securities = affected.associateWith { currencyOf(it) }
            val current = dao.tradesOf(affected).map { it.toCore() }
            val trade = Trade(id ?: TradePreview.NEW_ID, v.securityId, v.type, v.occurredAt, v.qtyE8, v.priceE8, v.feeMinor, v.amounts.gross)
            val change = if (old == null) TradeChange.Insert(trade) else TradeChange.Update(trade)
            when (val r = TradeEdits.check(current, change, clock(), securities)) {
                TradeEditResult.Ok -> {
                    val row = InvestTradeEntity(
                        id = id ?: 0,
                        securityId = v.securityId,
                        type = v.type,
                        occurredAt = v.occurredAt,
                        qtyE8 = v.qtyE8,
                        priceE8 = v.priceE8,
                        fee = v.feeMinor,
                        gross = v.amounts.gross,
                        note = v.note ?: old?.note ?: "",
                    )
                    if (old == null) {
                        TradeResult.Saved(dao.insertTrade(row))
                    } else {
                        dao.updateTrade(row)
                        TradeResult.Saved(old.id)
                    }
                }
                else -> TradeResult.Refused(r)
            }
        }
    }

    private suspend fun currencyOf(securityId: Long): InvestCurrency =
        requireNotNull(dao.currencyOfSecurity(securityId)) { "no security $securityId" }

    private fun InvestTradeEntity.toCore() = Trade(id, securityId, type, occurredAt, qtyE8, priceE8, fee, gross)

    // ---------- 识别结果批量保存 ----------

    /** 核对页要看的内容：组合、标的、记住的对应关系、全部交易，一个事务里读。 */
    suspend fun scanLibrary(): ScanLibrary = db.withTransaction {
        ScanLibrary(
            portfolios = dao.portfolios().map { PortfolioRef(it.id, it.currency) },
            securities = dao.allSecurities().map { ScanSecurity(it.id, it.portfolioId, it.name, it.code) },
            aliases = aliases().mapNotNull { (key, value) -> value.toLongOrNull()?.let { key.removePrefix(ALIAS_PREFIX) to it } }.toMap(),
            trades = dao.allTrades().map { it.toCore() },
            defaults = dao.portfolios().associate { it.id to readScanDefaults(it.id) }.filterValues { it != ScanDefaults() },
        )
    }

    /**
     * 把核对过的识别结果一次存完（F20-3）：在一个事务里建需要的新标的（同一组合里同一标的只建一个）、
     * 按时间写交易（同一分钟先买后卖，F20-14）、记住对应关系。卖出按整批存完后的最终结果检查（F20-17）。
     * 任何一行不行就整批回滚，返回是哪一行、为什么。
     */
    suspend fun saveBatch(rows: List<BatchTrade>): BatchSaveResult = try {
        db.withTransaction { BatchSaveResult.Saved(writeBatch(rows)) }
    } catch (e: BatchRejected) {
        BatchSaveResult.Rejected(e.index, e.reason)
    }

    /** 抛出去让事务回滚。 */
    private class BatchRejected(val index: Int, val reason: BatchRefusal) : RuntimeException()

    private suspend fun writeBatch(rows: List<BatchTrade>): List<Long> {
        val now = clock()
        // 先查每一行填的内容（和记一笔同一套），标的下一步才知道。
        val valid = rows.mapIndexed { i, r ->
            val draft = TradeDraft(r.type, 0, r.quantity, r.price, r.fee, r.occurredAt)
            when (val v = TradeDraftValidator.validate(draft, now)) {
                is TradeDraftResult.Invalid -> throw BatchRejected(i, BatchRefusal.Invalid(v.errors))
                is TradeDraftResult.Valid -> v
            }
        }
        val created = mutableListOf<InvestSecurityEntity>()
        val securityIds = rows.mapIndexed { i, r -> batchSecurity(i, r, created) }

        val ids = LongArray(rows.size)
        val order = rows.indices.sortedWith(
            compareBy<Int>({ valid[it].occurredAt }, { if (valid[it].type == TradeType.SELL) 1 else 0 }, { it }),
        )
        for (i in order) {
            val v = valid[i]
            ids[i] = dao.insertTrade(
                InvestTradeEntity(
                    securityId = securityIds[i],
                    type = v.type,
                    occurredAt = v.occurredAt,
                    qtyE8 = v.qtyE8,
                    priceE8 = v.priceE8,
                    fee = v.feeMinor,
                    gross = v.amounts.gross,
                    note = "",
                ),
            )
        }

        for (securityId in securityIds.distinct()) {
            val trades = dao.tradesOf(listOf(securityId)).map { it.toCore() }
            val oversell = PositionReplay.of(trades) as? SellExceedsHolding ?: continue
            val at = trades.first { it.id == oversell.tradeId }.occurredAt
            // 卖超的可能是库里原有的一笔（补录了更早的卖出）：指到本批里它之前最晚的那笔卖出。
            val sells = order.filter { securityIds[it] == securityId && valid[it].type == TradeType.SELL }
            val index = sells.firstOrNull { ids[it] == oversell.tradeId }
                ?: sells.lastOrNull { valid[it].occurredAt <= at }
                ?: order.first { securityIds[it] == securityId }
            throw BatchRejected(index, BatchRefusal.Oversell(oversell, at))
        }

        rows.forEachIndexed { i, r ->
            val key = r.aliasKey?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
            aliases().map { it.first }.filter { it.removePrefix(ALIAS_PREFIX).equals(key, ignoreCase = true) }
                .forEach { settings.delete(it) }
            settings.put(ALIAS_PREFIX + key, securityIds[i].toString())
        }
        return ids.toList()
    }

    /** 这一行记到哪个标的；要新建时建好，记进 [created]，同一批后面的行直接用。 */
    private suspend fun batchSecurity(index: Int, row: BatchTrade, created: MutableList<InvestSecurityEntity>): Long {
        fun reject(reason: BatchRefusal): Nothing = throw BatchRejected(index, reason)
        return when (val pick = row.security) {
            SecurityPick.Unpicked -> reject(BatchRefusal.NoSecurity)
            is SecurityPick.Existing -> {
                val currency = dao.currencyOfSecurity(pick.securityId) ?: reject(BatchRefusal.NoSecurity)
                if (currency != row.currency) reject(BatchRefusal.WrongCurrency)
                pick.securityId
            }
            is SecurityPick.New -> {
                val portfolio = pick.portfolioId?.let { dao.portfolio(it) } ?: reject(BatchRefusal.NoSecurity)
                if (portfolio.currency != row.currency) reject(BatchRefusal.WrongCurrency)
                val code = pick.code?.trim()?.takeIf { it.isNotEmpty() }
                val name = pick.name.trim()
                val same = created.filter {
                    it.portfolioId == portfolio.id &&
                        (it.name.equals(name, ignoreCase = true) || (code != null && it.code.equals(code, ignoreCase = true)))
                }
                val siblings = dao.securities(portfolio.id)
                if (same.isEmpty()) {
                    val checked = when (val c = checkSecurity(name, code.orEmpty(), siblings.map { it.key() }, null)) {
                        is Checked.Refused -> reject(BatchRefusal.BadSecurity(c.result))
                        is Checked.Valid -> c
                    }
                    val entity = InvestSecurityEntity(
                        portfolioId = portfolio.id,
                        marketId = null,
                        name = checked.name,
                        code = checked.code,
                        sortOrder = siblings.size,
                    )
                    val id = dao.insertSecurity(entity)
                    created += entity.copy(id = id)
                    return id
                }
                val match = same.singleOrNull() ?: reject(BatchRefusal.BadSecurity(SecurityResult.NameDuplicate))
                // 名称一样、代码不一样是两个标的，不能悄悄并成一个。
                if (code != null && match.code != null && !match.code.equals(code, ignoreCase = true)) {
                    reject(BatchRefusal.BadSecurity(SecurityResult.NameDuplicate))
                }
                if (code != null && match.code == null) {
                    val checked = when (val c = checkSecurity(match.name, code, siblings.map { it.key() }, match.id)) {
                        is Checked.Refused -> reject(BatchRefusal.BadSecurity(c.result))
                        is Checked.Valid -> c
                    }
                    val updated = match.copy(code = checked.code)
                    dao.updateSecurity(updated)
                    created[created.indexOf(match)] = updated
                }
                match.id
            }
        }
    }

    /** 记住的对应关系：完整的设置键 → 值。 */
    private suspend fun aliases(): List<Pair<String, String>> =
        settings.all().filter { it.key.startsWith(ALIAS_PREFIX) }.map { it.key to it.value }

    // ---------- 现价 ----------

    /** 手动填一次现价，记下账本时钟的当前时间（不能指定时间，F12-6）；历史全部保留。 */
    suspend fun enterPrice(securityId: Long, priceE8: Long): PriceResult = db.withTransaction {
        when {
            priceE8 <= 0 -> PriceResult.NotPositive
            priceE8 > PriceParser.MAX_E8 -> PriceResult.OverCap
            dao.security(securityId) == null -> PriceResult.NoSuchSecurity
            else -> PriceResult.Ok(dao.insertPrice(InvestPriceEntity(securityId = securityId, priceE8 = priceE8, enteredAt = clock())))
        }
    }

    /**
     * 批量更新现价（“保存 N 个”）：在一个事务里先查完整批，再一起写，记同一个时间（账本时钟只取一次）。
     * 和上次一样的价格也照记。任何一项不合格就一条都不写。
     */
    suspend fun enterPrices(list: List<PriceToSave>): PriceBatchWrite = db.withTransaction {
        val bad = list.firstOrNull { it.priceE8 !in 1..PriceParser.MAX_E8 || dao.security(it.securityId) == null }
        if (bad != null) return@withTransaction PriceBatchWrite.Rejected(bad.securityId)
        val now = clock()
        list.forEach { dao.insertPrice(InvestPriceEntity(securityId = it.securityId, priceE8 = it.priceE8, enteredAt = now)) }
        PriceBatchWrite.Ok(list.size)
    }

    // ---------- 清空 ----------

    /**
     * 清空本账本（D16）：在一个事务里删掉全部交易、现价、标的、兑换记录和资金记录。组合、市场、设置（本位币、参考汇率等）保留；记住的识别对应关系一起删（F20-18）。
     * 自增序号不重置，所以删掉的 id 以后不会再用。
     */
    suspend fun wipe() {
        db.withTransaction {
            dao.deleteAllTrades()
            dao.deleteAllPrices()
            dao.deleteAllSecurities()
            aliases().forEach { settings.delete(it.first) }
            dao.deleteAllExchanges()
            dao.deleteAllCash()
        }
    }

    // ---------- 总览的隐藏金额 ----------

    /** 总览是不是藏起金额（D21）。按账本记在自己的设置里。 */
    private suspend fun amountsHidden(): Boolean = settings.get(KEY_HIDE_AMOUNTS) == "true"

    /** 藏的变显示、显示的变藏；在一个事务里读和写，连点两次回到原样。 */
    suspend fun toggleAmountsHidden() {
        db.withTransaction { settings.put(KEY_HIDE_AMOUNTS, (!amountsHidden()).toString()) }
    }

    // ---------- 货币兑换 ----------

    /** 记一笔兑换（[ExchangeValidator]，时间用账本时钟查）。不合格就什么都不写。兑换不影响持仓和总资产。 */
    suspend fun saveExchange(draft: ExchangeDraft): ExchangeSaveResult = writeExchange(null, draft)

    /** 改一笔兑换，全部内容换成 [draft] 的。没有这条记录抛 [IllegalArgumentException]。 */
    suspend fun updateExchange(id: Long, draft: ExchangeDraft): ExchangeSaveResult = writeExchange(id, draft)

    /** 删一笔兑换。没有这条记录抛 [IllegalArgumentException]。 */
    suspend fun deleteExchange(id: Long) {
        db.withTransaction {
            requireExchange(id)
            dao.deleteExchange(id)
        }
    }


    /** 全部兑换记录，按 (时间, id) 从早到晚。 */
    suspend fun exchanges(): List<Exchange> = dao.allExchanges().map { it.toCore() }

    private suspend fun writeExchange(id: Long?, draft: ExchangeDraft): ExchangeSaveResult = db.withTransaction {
        if (id != null) requireExchange(id)
        when (val r = ExchangeValidator.validate(draft, clock())) {
            is ExchangeResult.Invalid -> ExchangeSaveResult.Invalid(r.errors)
            is ExchangeResult.Valid -> {
                val e = r.exchange
                val row = InvestExchangeEntity(id ?: 0, e.occurredAt, e.from, e.fromMinor, e.to, e.toE8, e.channel, e.note, e.fromExternal, e.toExternal)
                if (id == null) {
                    ExchangeSaveResult.Saved(dao.insertExchange(row))
                } else {
                    dao.updateExchange(row)
                    ExchangeSaveResult.Saved(id)
                }
            }
        }
    }

    private suspend fun requireExchange(id: Long) {
        requireNotNull(dao.exchange(id)) { "no exchange $id" }
    }

    // ---------- 资金（转入、转出、期初资金） ----------

    /** 记一笔资金（[CashValidator]，时间用账本时钟查）。不合格就什么都不写。 */
    suspend fun saveCash(draft: CashDraft): CashSaveResult = writeCash(null, draft)

    /** 改一条资金记录，全部内容换成 [draft] 的。没有这条记录抛 [IllegalArgumentException]。 */
    suspend fun updateCash(id: Long, draft: CashDraft): CashSaveResult = writeCash(id, draft)

    /** 删一条资金记录。没有这条记录抛 [IllegalArgumentException]。 */
    suspend fun deleteCash(id: Long) {
        db.withTransaction {
            requireNotNull(dao.cashEntry(id)) { "no cash entry $id" }
            dao.deleteCash(id)
        }
    }

    /** 一条资金记录；没有时 null。 */
    suspend fun cashEntry(id: Long): CashEntry? = dao.cashEntry(id)?.toCore()

    /** 全部资金记录，按 (时间, id) 从早到晚。 */
    suspend fun cashEntries(): List<CashEntry> = dao.allCash().map { it.toCore() }

    private suspend fun writeCash(id: Long?, draft: CashDraft): CashSaveResult = db.withTransaction {
        if (id != null) requireNotNull(dao.cashEntry(id)) { "no cash entry $id" }
        when (val r = CashValidator.validate(draft, clock())) {
            is CashResult.Invalid -> CashSaveResult.Invalid(r.errors)
            is CashResult.Valid -> {
                val c = r.entry
                val row = InvestCashEntity(id ?: 0, c.occurredAt, c.kind, c.currency, c.amountE8, c.channel, c.note)
                if (id == null) {
                    CashSaveResult.Saved(dao.insertCash(row))
                } else {
                    dao.updateCash(row)
                    CashSaveResult.Saved(id)
                }
            }
        }
    }

    // ---------- 本位币和参考汇率 ----------

    /** 本账本的本位币（设置 `invest.baseCurrency`）；没设或认不出时是人民币。 */
    suspend fun baseCurrency(): InvestCurrency =
        settings.get(KEY_BASE_CURRENCY)?.let { InvestCurrency.fromCode(it) } ?: InvestCurrency.CNY

    /** 本位币和各非本位币的参考汇率（`invest.rate.<CODE>`，乘以 1,000,000 的整数文本）；读不懂或超范围的当作没填。 */
    suspend fun rates(): InvestRates = db.withTransaction { readRates() }

    private suspend fun readRates(): InvestRates {
        val base = baseCurrency()
        val rates = InvestCurrency.entries.filter { it != base }.mapNotNull { c ->
            settings.get(rateKey(c))?.toLongOrNull()?.takeIf { it in 1..RateParser.MAX_MICROS }?.let { c to it }
        }.toMap()
        return InvestRates(base, rates)
    }

    /** 设一个币种的参考汇率（“1 [currency] = rateE6 / 1e6 本位币”）。只写设置，不动任何交易（F12-10）。 */
    suspend fun setRate(currency: InvestCurrency, rateE6: Long): RateResult = db.withTransaction {
        when {
            currency == baseCurrency() -> RateResult.BaseCurrency
            rateE6 <= 0 -> RateResult.NotPositive
            rateE6 > RateParser.MAX_MICROS -> RateResult.OverCap
            else -> {
                settings.put(rateKey(currency), rateE6.toString())
                RateResult.Ok
            }
        }
    }

    /** 清掉一个币种的参考汇率（这个币种的组合在总览里显示“缺汇率”）。 */
    suspend fun clearRate(currency: InvestCurrency) {
        settings.delete(rateKey(currency))
    }

    /**
     * 换本位币前的预览（PRD F14-1）：只读，不写库。每币种“现在 → 换完”、清空清单、总资产变化都在返回的模型里。
     * 已经是这个本位币返回 [BaseSwitchPreviewResult.NoOp]，不支持的币种返回 [BaseSwitchPreviewResult.Rejected]。
     * [zone] 只用于“今年已实现”这类按日历算的数字，不影响总资产。
     */
    suspend fun previewBaseSwitch(newBase: InvestCurrency, zone: ZoneId = ZoneId.systemDefault()): BaseSwitchPreviewResult {
        val snap = snapshot()
        val oldRates = snap.rates
        return when (val plan = BaseCurrencySwitch.plan(oldRates.base, newBase, oldRates.ratesE6)) {
            SwitchPlan.NoOp -> BaseSwitchPreviewResult.NoOp
            is SwitchPlan.Rejected -> BaseSwitchPreviewResult.Rejected(plan.reason)
            is SwitchPlan.Switched -> BaseSwitchPreviewResult.Preview(
                requireNotNull(BaseSwitchPreview.of(snap.overviewPortfolios(), oldRates, newBase, plan, clock(), zone)),
            )
        }
    }

    /**
     * 换本位币（PRD F14-1）：在一个事务里读旧本位币和旧汇率（读不懂或超范围的当作没填），用 [BaseCurrencySwitch] 重算，
     * 写新本位币和全部新汇率，删掉被清空的和过时的 `invest.rate.*`。只动 `invest.baseCurrency` 和 `invest.rate.*`，
     * 不碰别的设置，也不碰交易、兑换、现价、组合。任何一步出错整个事务回滚、异常照抛。
     * 同币种和被拒的币种什么都不写；同时调两次，只有一次是 [BaseSwitchResult.Switched]。
     */
    suspend fun switchBaseCurrency(newBase: InvestCurrency): BaseSwitchResult = db.withTransaction {
        val old = readRates()
        when (val plan = BaseCurrencySwitch.plan(old.base, newBase, old.ratesE6)) {
            SwitchPlan.NoOp -> BaseSwitchResult.NoOp
            is SwitchPlan.Rejected -> BaseSwitchResult.Rejected(plan.reason)
            is SwitchPlan.Switched -> {
                settings.put(KEY_BASE_CURRENCY, newBase.code)
                plan.ratesE6.forEach { (c, v) -> settings.put(rateKey(c), v.toString()) }
                val keep = plan.ratesE6.keys.map { rateKey(it) }.toSet()
                val stale = settings.all().map { it.key }.filter { it.startsWith(RATE_KEY_PREFIX) && it !in keep }
                stale.forEach { settings.delete(it) }
                // A stored rate that could not be read (junk text, zero, out of range) was treated as absent, so the plan
                // does not know it; still tell the user that currency's rate is gone.
                val planned = plan.changes.map { it.currency }.toSet()
                val unreadable = InvestCurrency.entries
                    .filter { it != old.base && it != newBase && it !in planned && rateKey(it) in stale }
                    .map { RateChange(it, null, null) }
                BaseSwitchResult.Switched((plan.changes + unreadable).sortedBy { it.currency.ordinal })
            }
        }
    }

    // ---------- 快照 ----------

    /**
     * 整本投资账本的数据：在一个事务里读出（读到的是同一时刻的状态），再在 computeDispatcher 上换成 core 类型、
     * 重放每个标的（WI-2/WI-4）。库里存的交易都是检查过的，重放不通说明数据坏了，抛 [IllegalStateException]。
     */
    suspend fun snapshot(): InvestSnapshot {
        val rows = db.withTransaction {
            SnapshotRows(
                readRates(), dao.portfolios(), dao.allSecurities(), dao.allTrades(), dao.allPrices(), amountsHidden(),
                dao.allCash().map { it.toCore() }, dao.allExchanges().map { it.toCore() },
            )
        }
        return withContext(computeDispatcher) { rows.toSnapshot() }
    }

    private class SnapshotRows(
        val rates: InvestRates,
        val portfolios: List<InvestPortfolioEntity>,
        val securities: List<InvestSecurityEntity>,
        val trades: List<InvestTradeEntity>,
        val prices: List<InvestPriceEntity>,
        val hidden: Boolean,
        val cash: List<CashEntry>,
        val exchanges: List<Exchange>,
    )

    private fun SnapshotRows.toSnapshot(): InvestSnapshot {
        val tradesBy = trades.groupBy { it.securityId }
        val pricesBy = prices.groupBy { it.securityId }
        val securitiesBy = securities.groupBy { it.portfolioId }
        return InvestSnapshot(
            rates = rates,
            amountsHidden = hidden,
            cash = cash,
            exchanges = exchanges,
            portfolios = portfolios.map { p ->
                PortfolioSnapshot(
                    portfolio = p,
                    securities = securitiesBy[p.id].orEmpty().map { s ->
                        val t = tradesBy[s.id].orEmpty().map { it.toCore() }
                        val e = pricesBy[s.id].orEmpty().map { PriceEntry(it.id, it.priceE8, it.enteredAt) }
                        val position = when (val r = PositionReplay.of(t)) {
                            is ReplayResult.Ok -> r.position
                            is SellExceedsHolding -> throw IllegalStateException("security ${s.id}: stored trades oversell: $r")
                        }
                        SecuritySnapshot(s, t, e, HoldingMetrics.of(position, PriceSource.latest(e, position)))
                    },
                )
            },
        )
    }

    private sealed interface Checked {
        data class Valid(val name: String, val code: String?) : Checked
        data class Refused(val result: SecurityResult) : Checked
    }

    /** 名称先查、代码后查（都用 [SecurityRules]）。 */
    private fun checkSecurity(name: String, code: String, siblings: List<SecurityKey>, selfId: Long?): Checked {
        val checkedName = when (val n = SecurityRules.name(name, siblings, selfId)) {
            is SecurityNameResult.Ok -> n.name
            SecurityNameResult.NameBlank -> return Checked.Refused(SecurityResult.NameBlank)
            SecurityNameResult.NameTooLong -> return Checked.Refused(SecurityResult.NameTooLong)
            SecurityNameResult.NameDuplicate -> return Checked.Refused(SecurityResult.NameDuplicate)
        }
        return when (val c = SecurityRules.code(code, siblings, selfId)) {
            is SecurityCodeResult.Ok -> Checked.Valid(checkedName, c.code)
            SecurityCodeResult.CodeTooLong -> Checked.Refused(SecurityResult.CodeTooLong)
            SecurityCodeResult.CodeDuplicate -> Checked.Refused(SecurityResult.CodeDuplicate)
        }
    }

    private fun InvestSecurityEntity.key() = SecurityKey(id, name, code)

    private fun InvestNameResult.toPortfolioRefusal(): PortfolioResult = when (this) {
        InvestNameResult.Blank -> PortfolioResult.Blank
        InvestNameResult.TooLong -> PortfolioResult.TooLong
        InvestNameResult.Duplicate -> PortfolioResult.Duplicate
        is InvestNameResult.Ok -> error("not a refusal")
    }

    private fun InvestNameResult.toMarketRefusal(): MarketResult = when (this) {
        InvestNameResult.Blank -> MarketResult.Blank
        InvestNameResult.TooLong -> MarketResult.TooLong
        InvestNameResult.Duplicate -> MarketResult.Duplicate
        is InvestNameResult.Ok -> error("not a refusal")
    }

    private companion object {
        const val KEY_LAST_PORTFOLIO = "invest.lastPortfolioId"

        /** 总览藏起金额："true" 是藏。 */
        const val KEY_HIDE_AMOUNTS = "invest.hideAmounts"

        /** 识别出的代码或名称对应哪个标的（F20-16）：`invest.alias.<识别出的文字>` = 标的 id。 */
        const val ALIAS_PREFIX = "invest.alias."

        /** 组合的图片识别默认手续费、默认时间（F20-23）：`invest.pfFee.<组合 id>`、`invest.pfTime.<组合 id>`。 */
        private fun feeKey(portfolioId: Long): String = "invest.pfFee.$portfolioId"

        private fun timeKey(portfolioId: Long): String = "invest.pfTime.$portfolioId"

        /** 参考汇率的设置键：`invest.rate.<CODE>`。 */
        const val RATE_KEY_PREFIX = "invest.rate."

        fun rateKey(currency: InvestCurrency): String = RATE_KEY_PREFIX + currency.code
    }
}
