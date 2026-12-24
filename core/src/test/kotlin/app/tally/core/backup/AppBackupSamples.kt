package app.tally.core.backup

import app.tally.core.entry.EntryType
import app.tally.core.invest.CashKind
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestTradeGen
import app.tally.core.invest.TradeAmountsResult
import app.tally.core.invest.TradeMath
import app.tally.core.invest.TradeType
import app.tally.core.ledger.LedgerType
import app.tally.core.money.Currency
import app.tally.core.notify.EntrySource
import app.tally.core.recurring.Frequency
import io.kotest.property.Arb
import io.kotest.property.RandomSource
import io.kotest.property.arbitrary.arbitrary
import kotlin.random.Random

/** 整机备份的样例（假数据）和随机生成器。 */
object AppBackupSamples {
    fun goldenText(): String =
        requireNotNull(javaClass.getResource("/backup/app-v8-sample.json")) { "golden v8 file missing" }.readText(Charsets.UTF_8)

    /** 第 7 版的同一份内容：没有资金记录，兑换没有来源和去向。读出来必须和 [goldenFromOld] 一样。 */
    fun goldenV7Text(): String =
        requireNotNull(javaClass.getResource("/backup/app-v7-sample.json")) { "golden v7 file missing" }.readText(Charsets.UTF_8)

    /** 第 6 版的同一份内容：换入金额叫 toMinor、单位是分，也没有资金记录。读出来必须和 [goldenFromOld] 一样。 */
    fun goldenV6Text(): String =
        requireNotNull(javaClass.getResource("/backup/app-v6-sample.json")) { "golden v6 file missing" }.readText(Charsets.UTF_8)

    private const val CREATED = 1_796_702_400_000L

    val goldenCashbook = BackupSnapshot(
        magic = "tally-backup",
        formatVersion = 5,
        createdAt = CREATED,
        categories = listOf(
            BackupCategory(1, null, EntryType.EXPENSE, "餐饮", 0, false, "🍜"),
            BackupCategory(2, 1, EntryType.EXPENSE, "三餐", 0, true, ""),
        ),
        tags = listOf(BackupTag(1, "旅行")),
        entries = listOf(
            BackupEntry(1, EntryType.EXPENSE, 3000, Currency.CNY, 3000, 1_000_000, 2, 1_796_472_900_000, "假午饭", 1_796_472_900_000, EntrySource.WECHAT),
            BackupEntry(2, EntryType.EXPENSE, 800, Currency.CNY, 800, 1_000_000, 2, 1_796_473_000_000, "", 1_796_473_000_000, null),
        ),
        entryTags = listOf(BackupEntryTag(1, 1)),
        settings = mapOf("rate.USD" to "7123400", "budget.total" to "500000"),
        categoryBudgets = listOf(BackupCategoryBudget(1, 150_000)),
        recurringRules = listOf(
            BackupRecurringRule(8, EntryType.EXPENSE, 2, Currency.CNY, 100, "", Frequency.MONTHLY, 20_742, null, 20_742, false, 1_795_000_000_000),
            BackupRecurringRule(7, EntryType.EXPENSE, 2, Currency.USD, 999, "假订阅", Frequency.MONTHLY, 20_742, 20_773, null, true, 1_795_000_000_000),
        ),
        merchantRules = listOf(BackupMerchantRule("虚构超市", EntryType.EXPENSE, 2, true)),
        pendingPayments = listOf(
            BackupPendingPayment(5, "ef56ab78", EntryType.INCOME, 1200, "", 1_796_700_100_000, 1_796_700_160_000, EntrySource.ALIPAY),
            BackupPendingPayment(4, "ab12cd34", EntryType.EXPENSE, 800, "星星便利店", 1_796_700_000_000, 1_796_700_060_000, null),
        ),
    )

    val goldenInvest = InvestBackup(
        portfolios = listOf(
            BackupPortfolio(1, "A股", "CNY", 6000, 0, "green"),
            BackupPortfolio(2, "美股", "USD", null, 1, null),
        ),
        markets = listOf(BackupMarket(1, "上交所")),
        securities = listOf(
            BackupSecurity(1, 1, 1, "沪深300ETF", "510300", 0),
            BackupSecurity(2, 2, null, "假标的", null, 0),
        ),
        trades = listOf(
            BackupTrade(1, 1, TradeType.BUY, 1_772_415_000_000, 100_000_000_000, 402_500_000, 500, 402_500, "定投"),
            BackupTrade(2, 1, TradeType.DIVIDEND, 1_780_279_200_000, 1_250_000_000, 0, 0, 0, ""),
            BackupTrade(3, 1, TradeType.SELL, 1_789_452_300_000, 20_000_000_000, 408_600_000, 500, 81_720, ""),
        ),
        prices = listOf(BackupPrice(1, 1, 408_600_000, 1_796_000_000_000)),
        exchanges = listOf(
            BackupExchange(1, 1_767_578_400_000, "CNY", 1_000_000, "USDT", 138_947_000_000, "银行", "", true, false),
            BackupExchange(3, 1_767_751_200_000, "USD", 100_000, "HKD", 780_000_000_000, "假渠道", "两项都填", false, false),
            BackupExchange(2, 1_767_664_800_000, "USDT", 50_000, "CNY", 361_250_000_000, "", "假备注", true, true),
        ),
        cash = listOf(
            BackupCash(1, 1_767_492_000_000, CashKind.IN, "CNY", 10_000_000_000_000, "银行", ""),
            BackupCash(2, 1_767_838_800_000, CashKind.OUT, "USDT", 1_234_567_800, "", "假备注"),
            BackupCash(3, 1_767_400_000_000, CashKind.OPENING, "HKD", 5_000_000, "", ""),
        ),
        settings = mapOf("invest.baseCurrency" to "CNY", "invest.rate.USD" to "7100000"),
    )

    /** 和 `backup/app-v8-sample.json` 一一对应。 */
    val golden = AppBackup(
        magic = "tally-backup",
        formatVersion = 10,
        createdAt = CREATED,
        ledgers = listOf(
            BackupLedger(1, "生活账本", LedgerType.CASHBOOK, "green", "book", goldenCashbook, null),
            BackupLedger(3, "A股", LedgerType.INVESTMENT, "navy", "chart", null, goldenInvest),
        ),
        lastUsedLedgerId = 3,
        targetLedgerId = 1,
    )

    /** 第 6、7 版的文件读进来的样子：没有资金记录，每笔兑换都是“账本外 → 账本外”。 */
    val goldenFromOld: AppBackup = golden.copy(
        ledgers = golden.ledgers.map { l ->
            val inv = l.invest ?: return@map l
            l.copy(invest = inv.copy(exchanges = inv.exchanges.map { it.copy(fromExternal = true, toExternal = true) }, cash = emptyList()))
        },
    )

    fun cashbookLedger(id: Long, name: String, snapshot: BackupSnapshot = goldenCashbook) =
        BackupLedger(id, name, LedgerType.CASHBOOK, "green", "book", snapshot, null)

    fun investLedger(id: Long, name: String, invest: InvestBackup = goldenInvest) =
        BackupLedger(id, name, LedgerType.INVESTMENT, "navy", "chart", null, invest)

    val emptyInvest = InvestBackup(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())

    private val names = listOf("生活账本", "旅行", "A股", "港美股", "恢复的账本 7", "🚀小金库", "Trip", "a\"b\\c")

    private fun invest(rnd: Random): InvestBackup {
        val codes = InvestCurrency.entries.map { it.code }
        val portfolios = List(rnd.nextInt(0, 4)) {
            BackupPortfolio(
                it + 1L, "组合$it", codes.random(rnd), if (rnd.nextBoolean()) rnd.nextInt(0, 10_001) else null, it,
                if (rnd.nextBoolean()) "green" else null,
            )
        }
        val markets = List(rnd.nextInt(0, 3)) { BackupMarket(it + 1L, "市场$it") }
        val securities = if (portfolios.isEmpty()) {
            emptyList()
        } else {
            List(rnd.nextInt(0, 5)) {
                BackupSecurity(
                    it + 1L, portfolios.random(rnd).id, if (markets.isEmpty() || rnd.nextBoolean()) null else markets.random(rnd).id,
                    "标的$it", if (rnd.nextBoolean()) "C$it" else null, it,
                )
            }
        }
        val trades = if (securities.isEmpty()) {
            emptyList()
        } else {
            InvestTradeGen.accepted(rnd, securities.map { it.id }, large = rnd.nextInt(4) == 0).map { t ->
                val amounts = TradeMath.amounts(t.type, t.qtyE8, t.priceE8, t.feeMinor) as TradeAmountsResult.Ok
                BackupTrade(t.id, t.securityId, t.type, t.occurredAt, t.qtyE8, t.priceE8, t.feeMinor, amounts.amounts.gross, "n${rnd.nextInt(10)}")
            }
        }
        val prices = if (securities.isEmpty()) {
            emptyList()
        } else {
            List(rnd.nextInt(0, 6)) {
                BackupPrice(it + 1L, securities.random(rnd).id, rnd.nextLong(1, 10_000_000_000_000_001L), rnd.nextLong())
            }
        }
        val exchanges = List(rnd.nextInt(0, 6)) {
            val (from, to) = codes.shuffled(rnd)
            // Both amounts within 1..1e6, so the 6-decimal rate is at least 0.000001 and fits.
            BackupExchange(it + 1L, rnd.nextLong(), from, rnd.nextLong(1, 1_000_001), to, rnd.nextLong(1, 1_000_001) * 1_000_000L, "渠道$it", "", rnd.nextBoolean(), rnd.nextBoolean())
        }
        val cash = List(rnd.nextInt(0, 5)) {
            BackupCash(it + 1L, rnd.nextLong(), CashKind.entries.random(rnd), codes.random(rnd), rnd.nextLong(1, 100_000_000_000_000_001L), "c$it", "")
        }
        val settings = buildMap {
            if (rnd.nextBoolean()) put("invest.baseCurrency", codes.random(rnd))
            if (rnd.nextBoolean()) put("invest.rate.USD", rnd.nextLong(1, 10_000_000).toString())
        }
        return InvestBackup(portfolios, markets, securities, trades, prices, exchanges, cash, settings)
    }

    /** 任意一份合法的整机备份：1～5 本账本，两种类型混合，不同账本里的行 id 重复。 */
    val validBackups: Arb<AppBackup> = arbitrary { rs: RandomSource ->
        val rnd = rs.random
        val count = rnd.nextInt(1, 6)
        val picked = names.shuffled(rnd).take(count)
        var id = 0L
        val ledgers = picked.map { name ->
            id += rnd.nextLong(1, 100)
            if (rnd.nextBoolean()) {
                cashbookLedger(id, name, BackupSamples.validSnapshots.sample(rs).value)
            } else {
                investLedger(id, name, invest(rnd))
            }
        }.shuffled(rnd)
        val cashbooks = ledgers.filter { it.type == LedgerType.CASHBOOK }
        AppBackup(
            createdAt = rnd.nextLong(),
            ledgers = ledgers,
            lastUsedLedgerId = ledgers.random(rnd).id,
            targetLedgerId = if (cashbooks.isEmpty()) null else cashbooks.random(rnd).id,
        )
    }
}
