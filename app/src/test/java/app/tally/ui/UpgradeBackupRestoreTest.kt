package app.tally.ui

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tally.core.backup.AppBackupDecodeResult
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerType
import app.tally.data.AppBackupFiles
import app.tally.data.NotificationRepository
import app.tally.data.TALLY_DB_VERSION
import app.tally.data.TallyDatabase
import app.tally.data.meta.MetaDatabase
import app.tally.ledger.LedgerFiles.Companion.MARKER
import app.tally.ledger.LedgerFiles.Companion.META
import app.tally.ledger.LedgerFiles.Companion.TALLY
import app.tally.ledger.HubRestore
import app.tally.ledger.LedgerHub
import app.tally.ledger.liveIds
import app.tally.ledger.rows
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * M8 WI-12（用例 12.2）：0.7.0 留下的文件（meta.db、tally.db、另两本账本，库第 7 版）用现在的代码打开，
 * 整机备份到文件，再从这个文件整机恢复：升级后每张表的每一行等于手算的应有值（第 7 版快照，只有价格两列按第 11 版乘 100），
 * 恢复后也一样，首页和总览的数字一样。
 * 第 7 版文件按导出的 7.json 建，用原始 SQL 写假数据，不经过要测的代码。
 *
 * 处理过的通知身份两本收支账本写得一样、没认出的通知和自动记账开关只在目标账本，
 * 所以整机恢复对“只属于这台手机”的几张表的处理规则之后，应当仍然逐行相同。
 * 唯一的例外：没认出的通知不进备份，恢复时按内容搬到新库、重新编号（只是库里的内部行号），比较时不看它的行号。
 *
 * 手算（现在是 2026-12-08 10:00，账都记在 12 月）：
 * 生活账本：支出 30.00 + 10.00 美元 × 7.2 = 102.00；收入 5,000.00；结余 4,898.00。
 * 旅行：支出 45.00。
 * 投资（人民币记账）：人民币组买 1000 × 4.025 费 5，现价 4.086 → 市值 4,086.00，投入 4,030.00；
 * 美元组买 10 × 400 费 1 美元，现价 410，汇率 7.2 → 市值 4,100 × 7.2 = 29,520.00，投入 4,001 × 7.2 = 28,807.20。
 * 总资产 33,606.00；投入 32,837.20；盈亏 +768.80；收益率 768.80 ÷ 32,837.20 = 2.34%。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class UpgradeBackupRestoreTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val tallyHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TallyDatabase::class.java)

    @get:Rule
    val metaHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MetaDatabase::class.java)

    private val h = LedgerUiHarness(rule)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.tearDown()

    private val travel = LedgerHub.fileName(2)
    private val invest = LedgerHub.fileName(3)
    private val oldFiles = listOf(TALLY, travel, invest)

    // ---------- 第 7 版的文件 ----------

    private fun at(month: Int, day: Int) = UiFixture.at(2026, month, day, 9, 0)

    private fun v7(name: String, seed: SupportSQLiteDatabase.() -> Unit) {
        val db = tallyHelper.createDatabase(name, 7)
        db.seed()
        db.close()
        assertEquals(7, h.files.userVersion(name))
    }

    private fun SupportSQLiteDatabase.categories() {
        execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (1, NULL, 'EXPENSE', '餐饮', 0, 0, '🍜')")
        execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (2, 1, 'EXPENSE', '三餐', 0, 0, '🍚')")
        execSQL("INSERT INTO category (id, parentId, type, name, sortOrder, hidden, icon) VALUES (3, NULL, 'INCOME', '工资', 0, 0, '💰')")
    }

    private fun SupportSQLiteDatabase.entry(id: Long, type: String, cents: Long, currency: String, original: Long, rate: Long, category: Long, day: Int, note: String) =
        execSQL(
            "INSERT INTO entry (id, type, cnyCents, currency, originalCents, rateMicros, categoryId, occurredAt, note, createdAt, source) " +
                "VALUES ($id, '$type', $cents, '$currency', $original, $rate, $category, ${at(12, day)}, '$note', ${at(12, day) + 1}, NULL)",
        )

    /** 两本收支账本处理过的身份一样。待确认的账身份的处理时间就是它的创建时间（记通知时两者同时写）。 */
    private fun SupportSQLiteDatabase.seen() {
        execSQL("INSERT INTO seen_notification VALUES ('假身份-待确认甲', ${at(12, 3)}, NULL)")
        execSQL("INSERT INTO seen_notification VALUES ('假身份-待确认乙', ${at(12, 3)}, NULL)")
    }

    private fun SupportSQLiteDatabase.cashbook(prefix: String, pending: String) {
        execSQL("INSERT INTO tag VALUES (1, '$prefix 标签')")
        execSQL("INSERT INTO entry_tag VALUES (1, 1)")
        execSQL("INSERT INTO category_budget VALUES (1, 150000)")
        val start = LocalDate.parse("2027-01-15").toEpochDay()
        execSQL(
            "INSERT INTO recurring_rule (id, type, categoryId, currency, originalCents, note, frequency, startDay, handledThroughDay, lastGeneratedDay, paused, createdAt) " +
                "VALUES (4, 'EXPENSE', 2, 'CNY', 300000, '$prefix 周期账', 'MONTHLY', $start, NULL, NULL, 0, ${at(12, 1)})",
        )
        execSQL(
            "INSERT INTO pending_payment (id, identity, type, cents, merchant, occurredAt, createdAt, source) " +
                "VALUES (7, '$pending', 'EXPENSE', 800, '虚构便利店', ${at(12, 3)}, ${at(12, 3)}, 'WECHAT')",
        )
        execSQL("INSERT INTO merchant_rule VALUES ('虚构超市', 'EXPENSE', 2, 1)")
        seen()
    }

    private fun writeV7Phone() {
        h.files.stop(checkNotNull(h.container))
        h.files.cleanUp()

        v7(TALLY) {
            categories()
            entry(1, "EXPENSE", 3000, "CNY", 3000, 1_000_000, 2, 1, "假午饭")
            entry(2, "EXPENSE", 7200, "USD", 1000, 7_200_000, 2, 2, "假的美元账")
            entry(3, "INCOME", 500_000, "CNY", 500_000, 1_000_000, 3, 5, "假工资")
            cashbook("生活", "假身份-待确认甲")
            execSQL("INSERT INTO setting VALUES ('rate.USD', '7200000')")
        }
        v7(travel) {
            categories()
            entry(1, "EXPENSE", 4500, "CNY", 4500, 1_000_000, 2, 3, "假车票")
            cashbook("旅行", "假身份-待确认乙")
            execSQL("INSERT INTO unrecognized_notification VALUES (3, 'com.tencent.mm', '假标题', '认不出的假原文', ${at(12, 4)})")
            execSQL("INSERT INTO setting VALUES ('${NotificationRepository.ENABLED_KEY}', 'true')")
            execSQL("INSERT INTO setting VALUES ('${NotificationRepository.ENABLED_AT_KEY}', '${at(12, 1)}')")
        }
        v7(invest) {
            execSQL("INSERT INTO invest_market (id, name) VALUES (1, '上交所')")
            execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (1, '人民币组', 'CNY', 6000, 0, 'blue')")
            execSQL("INSERT INTO invest_portfolio (id, name, currency, targetBp, sortOrder, colorKey) VALUES (2, '美股组', 'USD', 4000, 1, NULL)")
            execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (1, 1, 1, '沪深300ETF', '510300', 0)")
            execSQL("INSERT INTO invest_security (id, portfolioId, marketId, name, code, sortOrder) VALUES (2, 2, NULL, '指数基金', NULL, 0)")
            execSQL(
                "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) " +
                    "VALUES (9, 1, 'BUY', ${at(3, 2)}, 100000000000, 4025000, 500, 402500, '假的定投')",
            )
            execSQL(
                "INSERT INTO invest_trade (id, securityId, type, occurredAt, qtyE8, priceE6, fee, gross, note) " +
                    "VALUES (10, 2, 'BUY', ${at(2, 10)}, 1000000000, 400000000, 100, 400000, '')",
            )
            execSQL("INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES (2, 1, 4086000, ${at(12, 7)})")
            execSQL("INSERT INTO invest_price (id, securityId, priceE6, enteredAt) VALUES (3, 2, 410000000, ${at(12, 7)})")
            execSQL("INSERT INTO setting VALUES ('${LedgerHub.KEY_BASE_CURRENCY}', 'CNY')")
            execSQL("INSERT INTO setting VALUES ('invest.rate.USD', '7200000')")
        }

        val meta = metaHelper.createDatabase(META, 1)
        listOf(
            Triple(1L, "生活账本", LedgerType.CASHBOOK),
            Triple(2L, "旅行", LedgerType.CASHBOOK),
            Triple(3L, "投资", LedgerType.INVESTMENT),
        ).forEachIndexed { order, (id, name, type) ->
            meta.execSQL(
                "INSERT INTO ledger (id, name, type, color, icon, sortOrder, deleting) VALUES (?, ?, ?, ?, ?, ?, 0)",
                arrayOf<Any>(id, name, type.encode(), LedgerPalette.colors[order].key, LedgerDefaults.icon(type), order),
            )
        }
        meta.execSQL("INSERT INTO setting VALUES ('$MARKER', 'true')")
        meta.execSQL("INSERT INTO setting VALUES ('ledger.lastId', '3')")
        meta.execSQL("INSERT INTO setting VALUES ('target.ledgerId', '2')")
        meta.close()
    }

    /**
     * 升级后应有的行：手算的字面值，不调用 Migrations。
     * 第 11 版把两张表的价格从放大 1e6 改成放大 1e8（列名 priceE6 → priceE8，乘 100），其余每张表的每一行和第 7 版一字不差；
     * 第 8、10 版新加的 invest_exchange、invest_cash 是空表，dump 不出行。
     */
    private fun upgradedRows(): Map<String, String> = mapOf(
        // 买入 9：4025000 × 100 = 402500000
        "invest_trade: 9|1|BUY|${at(3, 2)}|100000000000|4025000|500|402500|假的定投" to
            "invest_trade: 9|1|BUY|${at(3, 2)}|100000000000|402500000|500|402500|假的定投",
        // 买入 10：400000000 × 100 = 40000000000
        "invest_trade: 10|2|BUY|${at(2, 10)}|1000000000|400000000|100|400000|" to
            "invest_trade: 10|2|BUY|${at(2, 10)}|1000000000|40000000000|100|400000|",
        // 现价 2：4086000 × 100 = 408600000
        "invest_price: 2|1|4086000|${at(12, 7)}" to "invest_price: 2|1|408600000|${at(12, 7)}",
        // 现价 3：410000000 × 100 = 41000000000
        "invest_price: 3|2|410000000|${at(12, 7)}" to "invest_price: 3|2|41000000000|${at(12, 7)}",
    )

    /** 第 7 版的 dump 按 [upgradedRows] 换掉那四行（dump 每张表内按文字排序，换完重排）。 */
    private fun expectedAfterUpgrade(v7: Map<String, List<String>>): Map<String, List<String>> {
        val changes = upgradedRows()
        return v7.mapValues { (_, rows) ->
            val tables = rows.map { it.substringBefore(": ") }.distinct()
            val mapped = rows.map { changes[it] ?: it }
            tables.flatMap { t -> mapped.filter { it.substringBefore(": ") == t }.sorted() }
        }
    }

    /** [LedgerFiles.dump] 的行去掉没认出的通知的内部行号。 */
    private fun comparable(rows: List<String>): List<String> =
        rows.map { it.replace(Regex("^unrecognized_notification: \\d+\\|"), "unrecognized_notification: ") }

    // ---------- 界面 ----------

    private fun cell(label: String, value: String): SemanticsMatcher = hasText(label) and hasText(value) and !hasClickAction()

    private fun overviewTexts(): List<String> =
        rule.onAllNodes(hasAnyAncestor(INVEST_OVERVIEW), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun assertHome(expense: String, income: String, balance: String) {
        h.see("支出 $expense", summaryCell("支出", expense))
        h.see("收入 $income", summaryCell("收入", income))
        h.see("结余 $balance", summaryCell("结余", balance))
    }

    /** 从停在投资账本开始看三本账本的数字，再回到投资账本。返回总览上的全部文字。 */
    private fun assertFigures(): List<String> {
        h.see("停在上次用的投资账本", ledgerButton("投资"))
        h.see("总资产", hasText("¥33,606.00"))
        h.see("浮动盈亏", cell("浮动盈亏", "+768.80"))
        h.see("收益率", cell("收益率", "+2.34%"))
        val texts = overviewTexts()
        h.switchLedger("投资", "生活账本")
        assertHome("102.00", "5,000.00", "4,898.00")
        h.switchLedger("生活账本", "旅行")
        assertHome("45.00", "0.00", "-45.00")
        h.switchLedger("旅行", "投资")
        return texts
    }

    private fun closeApp() {
        h.scenario?.close()
    }

    // ---------- 12.2 ----------

    /** 只看数据、不开界面：升级的行变化错了，直接在这里报出是哪一行，不被前面的界面数字先拦下。 */
    @Test
    fun `M8-12_2 rows a v7 phone upgrades to exactly the hand-computed rows`() {
        writeV7Phone()
        for (name in oldFiles) assertEquals("还是第 7 版：$name", 7, h.files.userVersion(name))
        val expected = expectedAfterUpgrade(oldFiles.associateWith { h.files.dump(it) })

        h.start()
        // 经 hub 逐本打开库（不走备份：备份自己的检查会先拦下错的数据，报不出是哪一行）
        for (id in 1L..3L) h.on(id) { it.db.openHelper.writableDatabase }
        for (name in oldFiles) {
            assertEquals("升到现在的版本：$name", TALLY_DB_VERSION, h.files.userVersion(name))
            assertEquals("升级后每一行：$name", expected[name], h.files.dump(name))
        }
    }

    @Test
    fun `M8-12_2 a v7 phone keeps every row and every figure through upgrade, backup and full restore`() {
        writeV7Phone()
        // 快照必须取自还没被打开过的第 7 版文件；先开 hub 再取，比的就是“升级后和升级后”
        for (name in oldFiles) assertEquals("还是第 7 版：$name", 7, h.files.userVersion(name))
        val before = oldFiles.associateWith { h.files.dump(it) }
        val expected = expectedAfterUpgrade(before)
        // 手算的四行确实在第 7 版里、确实被换掉了：预期和快照恰好差这四行
        val investBefore = before.getValue(invest)
        val investExpected = expected.getValue(invest)
        assertEquals("第 7 版里有要换的四行：${investBefore}", upgradedRows().keys, upgradedRows().keys.filter { it in investBefore }.toSet())
        assertEquals("只少这四行", upgradedRows().keys, (investBefore - investExpected.toSet()).toSet())
        assertEquals("只多这四行", upgradedRows().values.toSet(), (investExpected - investBefore.toSet()).toSet())
        assertTrue("买入 9 在变化里", (investBefore - investExpected.toSet()).any { it.startsWith("invest_trade: 9|") })
        assertEquals("收支账本升级后不变：$TALLY", before.getValue(TALLY), expected.getValue(TALLY))
        assertEquals("收支账本升级后不变：$travel", before.getValue(travel), expected.getValue(travel))

        h.start()
        val ledgersBefore = h.files.ledgerRows()

        h.launch()
        // 备份提醒是另读的，等它出来再记下整页文字
        h.see("备份提醒", hasText("还没备份过"))
        val texts = assertFigures()
        closeApp()

        // 备份到文件（这一步会读全部账本，也就全部升到现在的版本 TALLY_DB_VERSION）
        val file = tmp.newFile("full.json")
        val files = AppBackupFiles(h.hub, h.app.contentResolver) {}
        assertTrue(runBlocking { files.writeTo(Uri.fromFile(file)) })
        for (name in oldFiles) {
            assertEquals("升到现在的版本：$name", TALLY_DB_VERSION, h.files.userVersion(name))
            assertEquals("升级后每一行：$name", expected[name], h.files.dump(name))
            assertEquals("新表是空的：$name", 0, h.files.count(name, "invest_exchange"))
            assertEquals("新表是空的（invest_cash）：$name", 0, h.files.count(name, "invest_cash"))
        }

        val decoded = runBlocking { files.readFrom(Uri.fromFile(file)) }
        assertTrue("$decoded", decoded is AppBackupDecodeResult.Full)
        assertEquals(HubRestore.Ok, runBlocking { h.hub.restoreAll((decoded as AppBackupDecodeResult.Full).backup) })

        // 进程重开后看
        h.restart()
        val ids = h.files.liveIds()
        assertEquals(3, ids.size)
        assertTrue("恢复建的是新账本：$ids", ids.all { it > 3 })
        for ((old, id) in oldFiles.zip(ids)) {
            assertEquals(
                "恢复后每张表的每一行和升级后应有的一样：$old",
                comparable(expected.getValue(old)),
                comparable(h.files.dump(LedgerHub.fileName(id))),
            )
        }
        assertEquals(ledgersBefore, h.files.ledgerRows())
        assertEquals(listOf(ids[2].toString()), h.files.rows(META, "SELECT value FROM setting WHERE `key` = 'ledger.lastId'"))
        assertEquals(listOf(ids[1].toString()), h.files.rows(META, "SELECT value FROM setting WHERE `key` = 'target.ledgerId'"))
        // F21-5：旧版升级上来没有备份记录，总览上有“还没备份过”提醒；备份过以后提醒没了，其余一字不变
        val reminder = listOf("还没备份过", "手机丢了或卸载，账会跟着没　点这里去备份")
        assertTrue("升级上来该提醒还没备份过：$texts", texts.containsAll(reminder))
        assertEquals("恢复后总览除了备份提醒一字不变", texts - reminder.toSet(), assertFigures())
    }
}
