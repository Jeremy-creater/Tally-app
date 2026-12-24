package app.tally.core.invest.scan

import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestNames
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.SecurityCodeResult
import app.tally.core.invest.SecurityKey
import app.tally.core.invest.SecurityNameResult
import app.tally.core.invest.SecurityRules
import app.tally.core.invest.TradeDraft
import app.tally.core.invest.TradeDraftField
import app.tally.core.invest.TradeDraftResult
import app.tally.core.invest.TradeDraftValidator
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import app.tally.core.money.MoneyResult
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** 识别结果 → 可核对的行（F20-3～F20-9、F20-11～F20-13、F20-20）。纯计算，不读系统时间。 */
object ReviewRules {
    /** 图上金额与“数量 × 价格取到分”最多差这么多分（F20-12）。 */
    private const val TOLERANCE_MINOR = 1L
    private const val MINUTE_MS = 60_000L
    /** 一个 6 位小数单位是多少个 8 位小数单位，以及它的一半（四舍五入用）。 */
    private const val E8_PER_E6 = 100L
    private const val HALF_E6 = E8_PER_E6 / 2

    /**
     * 只在币种相同的组合里找：先代码，再名称，最后记住过的对应关系；都不分大小写。
     * 同一级里有好几个时不自动挑。
     */
    fun match(name: String?, code: String?, currency: InvestCurrency, library: ScanLibrary): SecurityMatch {
        val portfolios = library.portfolios.filter { it.currency == currency }.map { it.id }.toSet()
        val candidates = library.securities.filter { it.portfolioId in portfolios }
        for (found in listOf(
            candidates.filter { InvestNames.same(code, it.code) },
            candidates.filter { InvestNames.same(name, it.name) },
        )) {
            if (found.size == 1) return SecurityMatch.Found(found.single().id)
            if (found.size > 1) return SecurityMatch.Ambiguous(found.map { it.id }.sorted())
        }
        for (key in listOfNotNull(code, name)) {
            val id = library.aliases.entries.firstOrNull { InvestNames.same(key, it.key) }?.value ?: continue
            if (candidates.any { it.id == id }) return SecurityMatch.Found(id)
        }
        return SecurityMatch.NotFound
    }

    /** 一笔识别结果的初始内容；认不出的项留空。 */
    fun draft(trade: RecognizedTrade, library: ScanLibrary): ReviewDraft {
        val pick = when (val m = match(trade.name, trade.code, trade.currency, library)) {
            is SecurityMatch.Found -> SecurityPick.Existing(m.securityId)
            is SecurityMatch.Ambiguous -> SecurityPick.Unpicked
            SecurityMatch.NotFound -> (trade.name ?: trade.code)
                ?.let { SecurityPick.New(null, it, trade.code) } ?: SecurityPick.Unpicked
        }
        return ReviewDraft(
            recognizedName = trade.name,
            recognizedCode = trade.code,
            currency = trade.currency,
            security = pick,
            type = trade.type,
            quantity = trade.qtyE8?.let(QuantityParser::formatPlain).orEmpty(),
            price = trade.priceE8?.takeUnless { trade.priceComputed }?.let(PriceParser::formatPlain),
            fee = trade.feeMinor?.let(FeeParser::formatPlain),
            date = trade.date,
            time = trade.time,
            shownAmountMinor = trade.amountMinor,
            quantityDisagrees = trade.quantityDisagrees,
        )
    }

    /**
     * 一批识别结果的初始内容。记一笔页上已经选了标的（[selectedSecurityId]）时整批记到它上（F20-24）；
     * 它已删掉、有一笔币种和它的组合不同、或认出了不止一个标的时，整批照常按图上的。
     */
    fun drafts(trades: List<RecognizedTrade>, library: ScanLibrary, selectedSecurityId: Long?): List<ReviewDraft> {
        val drafts = trades.map { draft(it, library) }
        val selected = library.securities.firstOrNull { it.id == selectedSecurityId } ?: return drafts
        val currency = library.portfolios.firstOrNull { it.id == selected.portfolioId }?.currency
        if (trades.any { it.currency != currency } || !oneSecurity(trades, library)) return drafts
        return drafts.zip(trades) { draft, trade ->
            // 账本里对不上任何标的的写法才记住，别的标的的名字不改指（F20-16）
            val unknown = match(trade.name, trade.code, trade.currency, library) == SecurityMatch.NotFound
            draft.copy(security = SecurityPick.Existing(selected.id), rememberAlias = unknown)
        }
    }

    /** 认出了名称或代码的行两两比：对上同一个已有标的，或代码相同，或代码不冲突且名称相同。 */
    private fun oneSecurity(trades: List<RecognizedTrade>, library: ScanLibrary): Boolean {
        val named = trades.filter { it.name != null || it.code != null }
            .map { it to match(it.name, it.code, it.currency, library) }
        return named.indices.all { i ->
            val (a, found) = named[i]
            named.subList(i + 1, named.size).all { (b, other) ->
                (found is SecurityMatch.Found && found == other) || InvestNames.same(a.code, b.code) ||
                    ((a.code == null || b.code == null) && InvestNames.same(a.name, b.name))
            }
        }
    }

    /** 整批一起算：查重要看同批里前面的行。[now] 是账本时钟，[zone] 是账本时区。结果和 [drafts] 一一对应。 */
    fun review(drafts: List<ReviewDraft>, library: ScanLibrary, now: Long, zone: ZoneId): List<ReviewRow> {
        val computed = drafts.map { compute(it, defaultsFor(it, library), now, zone) }
        return computed.mapIndexed { i, row ->
            val flags = buildSet {
                if (row.amountCheck == AmountCheck.MISMATCH) add(ReviewFlag.AMOUNT_MISMATCH)
                if (row.draft.quantityDisagrees) add(ReviewFlag.QUANTITY_DISAGREES)
                if (inLedger(row, library, zone) || computed.subList(0, i).any { sameInBatch(it, row, zone) }) {
                    add(ReviewFlag.POSSIBLE_DUPLICATE)
                }
                if (beforeOpening(row.draft, library, zone)) add(ReviewFlag.BEFORE_OPENING)
            }
            val problems = securityProblems(row.draft, library) + row.problems
            val batch = if (problems.isNotEmpty()) null else BatchTrade(
                security = row.draft.security,
                currency = row.draft.currency,
                type = row.draft.type!!,
                quantity = row.draft.quantity,
                price = row.price,
                fee = row.fee,
                occurredAt = row.occurredAt!!,
                aliasKey = if (row.draft.rememberAlias) row.draft.recognizedCode ?: row.draft.recognizedName else null,
            )
            ReviewRow(
                price = row.price,
                priceComputed = row.draft.price == null && row.price.isNotEmpty(),
                fee = row.fee,
                totalMinor = row.totalMinor,
                amountCheck = row.amountCheck,
                occurredAt = row.occurredAt,
                timeAssumed = row.draft.date != null && row.draft.time == null,
                feeDefaulted = row.draft.fee == null && row.fee.isNotEmpty(),
                dateOnlyTime = dateOnlyTime(row.defaults),
                flags = flags,
                problems = problems,
                batch = batch,
                onImageName = onImageName(row.draft, library),
            )
        }
    }

    /** 记到已有标的、而图上的名称和代码都和它不同时，图上写的是什么（F20-24）。 */
    private fun onImageName(draft: ReviewDraft, library: ScanLibrary): String? {
        val pick = draft.security as? SecurityPick.Existing ?: return null
        val security = library.securities.firstOrNull { it.id == pick.securityId } ?: return null
        val same = InvestNames.same(draft.recognizedName, security.name) || InvestNames.same(draft.recognizedCode, security.code)
        return if (same) null else draft.recognizedName ?: draft.recognizedCode
    }

    /** 一行自己就能算出来的部分。 */
    private class Computed(
        val draft: ReviewDraft,
        /** 记到的标的所在组合的默认值。 */
        val defaults: ScanDefaults,
        val fee: String,
        val price: String,
        val qtyE8: Long?,
        val priceE8: Long?,
        val occurredAt: Long?,
        val totalMinor: Long?,
        val amountCheck: AmountCheck,
        val problems: List<ReviewProblem>,
    )

    private fun compute(draft: ReviewDraft, defaults: ScanDefaults, now: Long, zone: ZoneId): Computed {
        // 分红没有手续费；类型还没选时先按买卖给默认值
        val dividend = draft.type == TradeType.DIVIDEND
        val defaultFee = defaults.feeMinor?.let(FeeParser::formatPlain).orEmpty()
        // 分红不带手续费；草稿里的留着，改回买卖时还在
        val fee = if (dividend) "" else draft.fee ?: defaultFee
        val qty = (QuantityParser.parse(draft.quantity) as? MoneyResult.Ok)?.value
        val price = draft.price
            ?: ScanValues.backPriceE8(draft.shownAmountMinor, qty)?.let(PriceParser::formatPlain).orEmpty()
        val priceE8 = if (draft.type == TradeType.DIVIDEND) 0L else (PriceParser.parse(price) as? MoneyResult.Ok)?.value
        val occurredAt = draft.date?.let { occurredAt(it, draft.time, dateOnlyTime(defaults), now, zone) }

        val problems = mutableListOf<ReviewProblem>()
        if (draft.type == null) problems += ReviewProblem(ReviewField.TYPE, "请选买入还是卖出")
        if (draft.date == null) problems += ReviewProblem(ReviewField.DATE, "请填日期")
        if (occurredAt != null && occurredAt > now) problems += ReviewProblem(ReviewField.TIME, "时间不能晚于现在")

        // 和记一笔用同一套校验和取整；标的和时间在这里单独查。
        val checked = TradeDraftValidator.validate(
            TradeDraft(draft.type ?: TradeType.BUY, 0, draft.quantity, price, fee, occurredAt ?: 0),
            now = Long.MAX_VALUE,
        )
        var total: Long? = null
        when (checked) {
            is TradeDraftResult.Valid -> if (draft.type != null) {
                total = if (draft.type == TradeType.SELL) checked.amounts.proceeds else checked.amounts.cost
            }
            is TradeDraftResult.Invalid -> checked.errors.forEach { (field, problem) ->
                val computedMissing = field == TradeDraftField.PRICE && draft.price == null &&
                    price.isEmpty() && draft.shownAmountMinor != null
                problems += ReviewProblem(
                    reviewField(field),
                    if (computedMissing) "价格算不出来，请手填" else problem.message,
                )
            }
        }

        var check = AmountCheck.NOT_CHECKED
        val shown = draft.shownAmountMinor
        if (shown != null && qty != null && priceE8 != null && draft.type != TradeType.DIVIDEND) {
            val gross = TradeMath.gross(qty, priceE8)
            if (gross is MoneyResult.Ok) {
                check = if (abs(gross.value - shown) <= TOLERANCE_MINOR) AmountCheck.MATCH else AmountCheck.MISMATCH
            }
        }
        return Computed(draft, defaults, fee, price, qty, priceE8, occurredAt, total, check, problems)
    }

    private fun reviewField(field: TradeDraftField): ReviewField = when (field) {
        TradeDraftField.SECURITY -> ReviewField.SECURITY
        TradeDraftField.QUANTITY -> ReviewField.QUANTITY
        TradeDraftField.PRICE -> ReviewField.PRICE
        TradeDraftField.FEE -> ReviewField.FEE
        TradeDraftField.TIME -> ReviewField.TIME
        TradeDraftField.GROSS -> ReviewField.TOTAL
    }

    private fun dateOnlyTime(defaults: ScanDefaults): LocalTime = defaults.time ?: LocalTime.NOON

    /** 只有日期的记 [dateOnly]；是今天且还没到这个钟点时记当前时间（F20-11、F20-23）。精确到分钟。 */
    private fun occurredAt(date: LocalDate, time: LocalTime?, dateOnly: LocalTime, now: Long, zone: ZoneId): Long {
        if (time != null) return millis(LocalDateTime.of(date, time.truncatedTo(ChronoUnit.MINUTES)), zone)
        val assumed = millis(LocalDateTime.of(date, dateOnly), zone)
        return if (assumed > now && date == day(now, zone)) now - Math.floorMod(now, MINUTE_MS) else assumed
    }

    /** 记到的标的在哪个组合，就用哪个组合的默认值（F20-23）；还没定组合的行没有默认值。 */
    private fun defaultsFor(draft: ReviewDraft, library: ScanLibrary): ScanDefaults {
        val portfolio = when (val pick = draft.security) {
            is SecurityPick.Existing -> library.securities.firstOrNull { it.id == pick.securityId }?.portfolioId
            is SecurityPick.New -> pick.portfolioId
            SecurityPick.Unpicked -> null
        }
        return library.defaults[portfolio] ?: ScanDefaults()
    }

    private fun millis(time: LocalDateTime, zone: ZoneId): Long = time.atZone(zone).toInstant().toEpochMilli()

    private fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    private fun securityProblems(draft: ReviewDraft, library: ScanLibrary): List<ReviewProblem> {
        val currencies = library.portfolios.associate { it.id to it.currency }
        fun problem(field: ReviewField, message: String) = listOf(ReviewProblem(field, message))
        return when (val pick = draft.security) {
            SecurityPick.Unpicked -> problem(ReviewField.SECURITY, "请选标的")
            is SecurityPick.Existing -> {
                val portfolio = library.securities.firstOrNull { it.id == pick.securityId }?.portfolioId
                if (currencies[portfolio] == draft.currency) emptyList() else problem(ReviewField.SECURITY, "请选标的")
            }
            is SecurityPick.New -> {
                val id = pick.portfolioId
                if (id == null || currencies[id] != draft.currency) return problem(ReviewField.PORTFOLIO, "请选组合")
                val siblings = library.securities.filter { it.portfolioId == id }.map { SecurityKey(it.id, it.name, it.code) }
                val name = when (SecurityRules.name(pick.name, siblings)) {
                    is SecurityNameResult.Ok -> null
                    SecurityNameResult.NameBlank -> "请填标的名称"
                    SecurityNameResult.NameTooLong -> "标的名称太长"
                    SecurityNameResult.NameDuplicate -> "这个组合里已有同名标的"
                }
                val code = when (SecurityRules.code(pick.code.orEmpty(), siblings)) {
                    is SecurityCodeResult.Ok -> null
                    SecurityCodeResult.CodeTooLong -> "标的代码太长"
                    SecurityCodeResult.CodeDuplicate -> "这个组合里已有同代码标的"
                }
                (name ?: code)?.let { problem(ReviewField.SECURITY, it) } ?: emptyList()
            }
        }
    }

    /** 数量、价格、类型都相同（以前按 6 位小数存下的价格，和新价四舍五入到 6 位后一致也算）；行没认到时间、库里正好 12:00 或该行组合的默认时间时按天比，否则要同一分钟（F20-8、F20-13）。 */
    private fun inLedger(row: Computed, library: ScanLibrary, zone: ZoneId): Boolean {
        val pick = row.draft.security as? SecurityPick.Existing ?: return false
        val at = row.occurredAt ?: return false
        return library.trades.any { t ->
            val stored = Instant.ofEpochMilli(t.occurredAt).atZone(zone)
            val byDay = row.draft.time == null || stored.toLocalTime() == LocalTime.NOON ||
                stored.toLocalTime() == row.defaults.time
            t.securityId == pick.securityId && t.type != TradeType.OPENING && t.type == row.draft.type &&
                t.qtyE8 == row.qtyE8 && samePrice(t.priceE8, row.priceE8, computed = row.draft.price == null) &&
                if (byDay) stored.toLocalDate() == day(at, zone) else t.occurredAt / MINUTE_MS == at / MINUTE_MS
        }
    }

    /** 算出来的价格，以前是从精确值一次舍到 6 位的，和现在的 8 位值最多差半个 6 位单位（两个方向都算）。 */
    private fun samePrice(stored: Long, price: Long?, computed: Boolean): Boolean {
        if (price == null) return false
        if (stored == price || stored == (price + HALF_E6) / E8_PER_E6 * E8_PER_E6) return true
        return computed && stored % E8_PER_E6 == 0L && abs(stored - price) <= HALF_E6
    }

    private fun sameInBatch(earlier: Computed, row: Computed, zone: ZoneId): Boolean {
        val a = earlier.occurredAt ?: return false
        val b = row.occurredAt ?: return false
        if (row.qtyE8 == null || row.priceE8 == null || row.draft.type == null) return false
        val byDay = earlier.draft.time == null || row.draft.time == null
        return sameSecurity(earlier.draft, row.draft) && earlier.draft.type == row.draft.type &&
            earlier.qtyE8 == row.qtyE8 && earlier.priceE8 == row.priceE8 &&
            if (byDay) day(a, zone) == day(b, zone) else a == b
    }

    private fun sameSecurity(a: ReviewDraft, b: ReviewDraft): Boolean {
        val x = a.security
        val y = b.security
        if (x is SecurityPick.Existing || y is SecurityPick.Existing) return x == y
        fun name(d: ReviewDraft) = (d.security as? SecurityPick.New)?.name ?: d.recognizedName
        fun code(d: ReviewDraft) = (d.security as? SecurityPick.New)?.code ?: d.recognizedCode
        return a.currency == b.currency && (InvestNames.same(code(a), code(b)) || InvestNames.same(name(a), name(b)))
    }

    /** 不晚于该标的最近一条期初持仓的日期（账本时区的天），期初里已经包含（F20-9）。 */
    private fun beforeOpening(draft: ReviewDraft, library: ScanLibrary, zone: ZoneId): Boolean {
        val pick = draft.security as? SecurityPick.Existing ?: return false
        val date = draft.date ?: return false
        return library.trades.any {
            it.securityId == pick.securityId && it.type == TradeType.OPENING && date <= day(it.occurredAt, zone)
        }
    }
}
