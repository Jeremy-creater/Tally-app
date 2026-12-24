package app.tally.ui.invest

import app.tally.core.backup.BackupAge
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tally.core.invest.InvestCurrency
import app.tally.core.ledger.BarItem
import app.tally.core.ledger.BottomBarLayout
import app.tally.core.ledger.LedgerType
import app.tally.ledger.LedgerContainer
import app.tally.security.LedgerLockObserver
import app.tally.ui.FormSessions
import app.tally.ui.components.TallyBottomBar
import app.tally.ui.settings.LockCard
import app.tally.ui.settings.INVEST_WIPE_TEXTS
import app.tally.ui.settings.WipeCard
import app.tally.ui.settings.WipeViewModel

/** 投资账本总览页的标记（总览的文字随数据变，测试按标记找）。 */
const val INVEST_OVERVIEW_TAG = "investOverview"

/** 投资账本组合详情页的标记。 */
const val INVEST_PORTFOLIO_DETAIL_TAG = "investPortfolioDetail"

/** 投资账本单个标的页的标记。 */
const val INVEST_SECURITY_TAG = "investSecurity"

/** 投资账本流水页的标记。 */
const val INVEST_FLOW_TAG = "investFlow"

/** 投资账本设置页的标记。 */
const val INVEST_SETTINGS_TAG = "investSettings"

/** 投资账本“兑换”页的标记。 */
const val INVEST_EXCHANGE_TAG = "investExchange"

/** 兑换页的币种对卡片、月份标题、记录行。 */
const val INVEST_EXCHANGE_CARD_TAG = "investExchangeCard"
const val INVEST_EXCHANGE_MONTH_TAG = "investExchangeMonth"
const val INVEST_EXCHANGE_ROW_TAG = "investExchangeRow"

/** 新增、修改兑换的面板；面板里的换出行、换入行、两个币种按钮、下拉里的每一项、时间按钮、用过的渠道。 */
const val INVEST_EXCHANGE_PANEL_TAG = "investExchangePanel"
const val INVEST_EXCHANGE_FROM_TAG = "investExchangeFrom"
const val INVEST_EXCHANGE_TO_TAG = "investExchangeTo"
const val INVEST_EXCHANGE_FROM_CURRENCY_TAG = "investExchangeFromCurrency"
const val INVEST_EXCHANGE_TO_CURRENCY_TAG = "investExchangeToCurrency"
const val INVEST_EXCHANGE_CURRENCY_OPTION_TAG = "investExchangeCurrencyOption"
const val INVEST_EXCHANGE_TIME_TAG = "investExchangeTime"
const val INVEST_EXCHANGE_CHANNEL_CHIP_TAG = "exchangeChannelChip"
const val INVEST_EXCHANGE_NOTE_CHIP_TAG = "exchangeNoteChip"
const val INVEST_EXCHANGE_CHANNEL_OPTION_TAG = "investExchangeChannelOption"

/** 投资账本记一笔页的标记。 */
const val INVEST_TRADE_ENTRY_TAG = "investTradeEntry"

/** 批量更新现价页，和里面的每一行。 */
const val INVEST_PRICES_TAG = "investPrices"
const val INVEST_PRICE_ROW_TAG = "investPriceRow"

/** 记一笔页的数字键盘。 */
const val INVEST_KEYPAD_TAG = "investKeypad"

/** 记一笔页的组合按钮、组合下拉里的每一项、时间按钮、时间下面的错误提示。 */
const val INVEST_PORTFOLIO_CHIP_TAG = "investPortfolioChip"
const val INVEST_PORTFOLIO_OPTION_TAG = "investPortfolioOption"
const val INVEST_TIME_CHIP_TAG = "investTimeChip"
const val INVEST_TIME_ERROR_TAG = "investTimeError"

/**
 * 投资账本的全部页面（PRD F12，取代 M6 的占位页）：底栏 总览 / 流水 / ＋ / 兑换 / 设置，＋ 打开记一笔，
 * 记到的就是这本 [ledger]。ViewModel 的 key 都带账本 id，换账本时整块按新账本重建（外层还按账本 id 套了 key）。
 * 总览首页卡的“去更新”打开批量更新现价页（[InvestPriceBatchScreen]）。
 * 兑换页上的“＋”打开新增兑换的面板（[InvestExchangeScreen]），不进记一笔页。
 * 返回键：记一笔页回到打开它的页面；兑换面板开着时关掉面板；标的页回到组合详情，组合详情回到总览；其他页签回到总览；在总览上不拦（交给外层，退出 App）。
 * [backEnabled] 为假时（“我的账本”面板开着）不拦返回键，交给面板关掉自己。
 * 设置页的“备份与恢复”调 [onBackup]，“导出 CSV”调 [onExport]（两页都在外层画）；清空区在设置页最下面，清的是这本账本。
 * 组合页右上角 ✎ 打开组合编辑页，保存或返回后回到组合页，删掉后回总览。
 * 打开 App 从总览开始；锁屏解锁、从新建或管理账本页回来还在原来那页（界面状态由外层存着）。
 */
@Composable
fun InvestHome(
    ledger: LedgerContainer,
    ledgerButton: @Composable () -> Unit,
    backEnabled: Boolean,
    onBackup: () -> Unit,
    onExport: () -> Unit,
    ledgerName: String,
    lockEnabled: Boolean,
    onLockChange: (Boolean) -> Unit,
    scan: ScanEntry,
    backupReminder: BackupAge? = null,
    /** 投资账本密码（F22）；null 时设置页没有“账本密码”一项。 */
    ledgerLock: LedgerLockObserver? = null,
    /** 应用锁开关下面的一句提示（开着账本密码时关不掉应用锁，F22-5）；null 不显示。 */
    lockNote: String? = null,
) {
    val id = ledger.id
    var item by rememberSaveable { mutableStateOf(BarItem.OVERVIEW) }
    var entryOpen by rememberSaveable { mutableStateOf(false) }
    var entrySession by rememberSaveable { mutableIntStateOf(0) }
    // 总览上点开的组合；点“去填”“先建一个组合”时，切到设置页后要接着打开的东西
    var detailId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 详情页点开的标的、当前页签；正在改的交易（null 是新记）
    var securityId by rememberSaveable { mutableStateOf<Long?>(null) }
    var detailTab by rememberSaveable { mutableStateOf(DetailTab.HOLDINGS) }
    var entryTradeId by rememberSaveable { mutableStateOf<Long?>(null) }
    // 记一笔资金页开着没有、在改哪一条（null 是新记）；总览点“构成”打开的现金构成页
    var cashOpen by rememberSaveable { mutableStateOf(false) }
    var cashSession by rememberSaveable { mutableIntStateOf(0) }
    var cashId by rememberSaveable { mutableStateOf<Long?>(null) }
    var breakdownOpen by rememberSaveable { mutableStateOf(false) }
    // 详情页、流水页滚到哪里，去记一笔页、标的页再回来还在原处
    val detailScroll = rememberSaveableStateHolder()
    // 兑换页的面板开着没有、在改哪一笔（null 是新增）
    var exchangeOpen by rememberSaveable { mutableStateOf(false) }
    var exchangeSession by rememberSaveable { mutableIntStateOf(0) }
    var exchangeId by rememberSaveable { mutableStateOf<Long?>(null) }
    var rateToFill by rememberSaveable { mutableStateOf<InvestCurrency?>(null) }
    var newPortfolio by rememberSaveable { mutableStateOf(false) }
    // 批量更新现价页开着没有
    var pricesOpen by rememberSaveable { mutableStateOf(false) }
    var pricesSession by rememberSaveable { mutableIntStateOf(0) }
    // 组合页 ✎ 打开的编辑页：改的是哪个组合
    var editingPortfolio by rememberSaveable { mutableStateOf<Long?>(null) }
    var editSession by rememberSaveable { mutableIntStateOf(0) }
    // 每次进“设置”换一个会话号：上次没做完的清空确认不带过来
    var wipeSession by rememberSaveable { mutableIntStateOf(0) }

    fun show(next: BarItem) {
        if (next == BarItem.SETTINGS && item != BarItem.SETTINGS) wipeSession = FormSessions.next(wipeSession)
        item = next
    }

    fun closeDetail() {
        detailId?.let { detailScroll.removeState(it) }
        detailId = null
        securityId = null
    }

    fun openEntry(tradeId: Long?) {
        entryTradeId = tradeId
        entrySession = FormSessions.next(entrySession)
        entryOpen = true
    }

    fun openCash(id: Long?) {
        cashId = id
        cashSession = FormSessions.next(cashSession)
        cashOpen = true
    }

    fun openExchange(id: Long?) {
        exchangeId = id
        exchangeSession = FormSessions.next(exchangeSession)
        exchangeOpen = true
    }

    BackHandler(enabled = backEnabled && (entryOpen || cashOpen || breakdownOpen || detailId != null || item != BarItem.OVERVIEW)) {
        when {
            cashOpen -> cashOpen = false
            breakdownOpen -> breakdownOpen = false
            entryOpen -> entryOpen = false
            exchangeOpen -> exchangeOpen = false
            securityId != null -> securityId = null
            detailId != null -> closeDetail()
            else -> item = BarItem.OVERVIEW
        }
    }

    // 有等着核对的图（拍照、选图、分享）时先核对；返回手填或关掉后回到投资账本
    val request = scan.request
    if (request != null) {
        val images = remember(request) { scan.images(request) }
        InvestScanRoute(
            ledger,
            request.session,
            images,
            onClose = { entryOpen = false; scan.close() },
            onManual = { scan.close(); openEntry(null) },
            onLoaded = scan.loaded,
            selectedSecurityId = request.securityId,
        )
        return
    }

    if (cashOpen) {
        val vm = viewModel(key = "investCash-$id") { InvestCashEntryViewModel(ledger.invest, ledger.clock, ledger.zone) }
        InvestCashEntryScreen(
            vm,
            session = cashSession,
            entryId = cashId,
            onDone = { cashOpen = false },
            onTrade = { cashOpen = false; openEntry(null) },
        )
        return
    }

    if (breakdownOpen) {
        val vm = viewModel(key = "investCashBreakdown-$id") { InvestCashBreakdownViewModel(ledger.invest) }
        InvestCashBreakdownScreen(vm, onBack = { breakdownOpen = false })
        return
    }

    if (entryOpen) {
        val vm = viewModel(key = "investEntry-$id") { InvestTradeEntryViewModel(ledger.invest, ledger.clock, ledger.zone) }
        InvestTradeEntryScreen(
            vm,
            session = entrySession,
            onDone = { entryOpen = false },
            tradeId = entryTradeId,
            onCash = { entryOpen = false; openCash(null) },
            scan = scan,
        )
        return
    }

    val editing = editingPortfolio
    if (editing != null) {
        val vm = viewModel(key = "investEditPortfolio-$id") { InvestSettingsViewModel(ledger.invest, zone = ledger.zone) }
        InvestPortfolioEditPage(vm, editing, editSession) { deleted ->
            editingPortfolio = null
            if (deleted) closeDetail()
        }
        return
    }

    if (pricesOpen) {
        val vm = viewModel(key = "investPrices-$id") { InvestPriceBatchViewModel(ledger.invest) }
        // 返回键由这一页自己接（填了没存要先问一句）
        InvestPriceBatchScreen(vm, session = pricesSession, onClose = { pricesOpen = false })
        return
    }

    val bottomBar: @Composable () -> Unit = {
        TallyBottomBar(
            layout = BottomBarLayout.of(LedgerType.INVESTMENT),
            current = item,
            onItem = { show(it); closeDetail() },
            // 在兑换页“＋”是新增兑换，别处是记一笔交易
            onAdd = { if (item == BarItem.EXCHANGE) openExchange(null) else openEntry(null) },
        )
    }
    when (item) {
        BarItem.FLOW -> {
            val vm = viewModel(key = "investFlow-$id") { InvestFlowViewModel(ledger.invest, ledger.clock, ledger.zone) }
            // 进记一笔页改删，回来还停在原处
            detailScroll.SaveableStateProvider("flow") {
                InvestFlowScreen(vm, ledgerButton, onEditTrade = { openEntry(it) }, onEditCash = { openCash(it) }, onEditExchange = { openExchange(it) }, bottomBar = bottomBar)
            }
        }
        BarItem.EXCHANGE -> {
            val vm = viewModel(key = "investExchange-$id") { InvestExchangeViewModel(ledger.invest, ledger.clock, ledger.zone) }
            InvestExchangeScreen(
                vm,
                panel = if (exchangeOpen) ExchangePanelRequest(exchangeSession, exchangeId) else null,
                onAdd = { openExchange(null) },
                onEdit = { openExchange(it) },
                onClose = { exchangeOpen = false },
                bottomBar = bottomBar,
            )
        }
        BarItem.SETTINGS -> {
            val vm = viewModel(key = "investSettings-$id") { InvestSettingsViewModel(ledger.invest, zone = ledger.zone) }
            // 等本位币读出来再打开（新建组合默认用本位币）
            val base by vm.base.collectAsStateWithLifecycle()
            LaunchedEffect(base) {
                if (base == null) return@LaunchedEffect
                rateToFill?.let(vm::openRate)
                rateToFill = null
                if (newPortfolio) vm.newPortfolio()
                newPortfolio = false
            }
            val wipeVm = viewModel(key = "investWipe-$id") { WipeViewModel { ledger.invest.wipe() } }
            val wipeState by wipeVm.state.collectAsStateWithLifecycle()
            val pin = ledgerLock?.let { rememberLedgerPinSettings(id, it) }
            val pinPage = pin?.page
            if (pin != null && pinPage != null) {
                LedgerPinPageHost(pinPage, pin, id, ledgerName, checkNotNull(ledgerLock))
                return
            }
            InvestSettingsScreen(
                vm,
                bottomBar,
                onBackup,
                onExport,
                lock = {
                    LockCard(lockEnabled, onLockChange, lockNote)
                    pin?.let { LedgerPinCard(it, appLockOn = lockEnabled) }
                },
            ) {
                LaunchedEffect(wipeSession) { wipeVm.open(wipeSession) }
                WipeCard(wipeState, wipeVm, ledgerName, INVEST_WIPE_TEXTS)
            }
        }
        else -> {
            val detail = detailId
            if (detail != null) {
                val security = securityId
                if (security != null) {
                    val vm = viewModel(key = "investSecurity-$id") { InvestSecurityViewModel(ledger.invest, ledger.clock, ledger.zone) }
                    InvestSecurityScreen(
                        vm,
                        security,
                        // 移到别的组合后，返回键回到新组合
                        onPortfolio = { detailId = it },
                        onBack = { securityId = null },
                        onEditTrade = { openEntry(it) },
                        bottomBar = bottomBar,
                    )
                } else {
                    val vm = viewModel(key = "investPortfolio-$id") { InvestPortfolioViewModel(ledger.invest, ledger.clock, ledger.zone) }
                    detailScroll.SaveableStateProvider(detail) {
                        InvestPortfolioDetailScreen(
                            vm,
                            detail,
                            tab = detailTab,
                            onTab = { detailTab = it },
                            onBack = { closeDetail() },
                            onEditTrade = { openEntry(it) },
                            onOpenSecurity = { securityId = it },
                            onEdit = { editSession = FormSessions.next(editSession); editingPortfolio = detail },
                            bottomBar = bottomBar,
                        )
                    }
                }
            } else {
                val vm = viewModel(key = "investOverview-$id") { InvestOverviewViewModel(ledger.invest, ledger.clock, ledger.zone) }
                // 每次回到总览都重读（刚记了一笔、改了设置）
                LaunchedEffect(Unit) { vm.refresh() }
                InvestOverviewScreen(
                    vm,
                    ledgerButton,
                    bottomBar,
                    onFillRate = { rateToFill = it; show(BarItem.SETTINGS) },
                    onNewPortfolio = { newPortfolio = true; show(BarItem.SETTINGS) },
                    onOpen = { detailTab = DetailTab.HOLDINGS; detailId = it },
                    onUpdatePrices = { pricesSession = FormSessions.next(pricesSession); pricesOpen = true },
                    onCashBreakdown = { breakdownOpen = true },
                    backupReminder = backupReminder,
                    onBackup = onBackup,
                )
            }
        }
    }
}
