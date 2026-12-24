package app.tally.ui

import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tally.data.AppBackupFiles
import app.tally.data.ExportRepository
import app.tally.data.invest.InvestExportRepository
import app.tally.ui.auto.AutoRecordScreen
import app.tally.ui.auto.AutoRecordViewModel
import app.tally.security.AppLockObserver
import app.tally.security.LedgerLockObserver
import app.tally.core.lock.LedgerGate
import app.tally.core.lock.ledgerContentVisible
import app.tally.ui.backup.AppBackupViewModel
import app.tally.ui.backup.BackupScreen
import app.tally.ui.backup.backupReminder
import app.tally.ui.backup.BackupPasswordDialog
import app.tally.ui.backup.RestoreConfirmDialog
import app.tally.ui.backup.RestoreResultDialog
import app.tally.ui.backup.RestoringLayer
import app.tally.ui.browse.SearchScreen
import app.tally.ui.browse.SearchViewModel
import app.tally.ui.browse.TagViewScreen
import app.tally.ui.browse.TagViewViewModel
import app.tally.ui.components.Tab
import app.tally.ui.components.TallyBottomBar
import app.tally.ui.budget.BudgetScreen
import app.tally.ui.budget.BudgetViewModel
import app.tally.ui.export.ExportScreen
import app.tally.ui.files.FileTaskViewModel
import app.tally.ui.files.BackupPickers
import app.tally.ui.files.rememberBackupPickers
import app.tally.ui.files.rememberFilePickers
import app.tally.ui.files.rememberInvestPickers
import app.tally.ui.home.HomeScreen
import app.tally.security.BiometricGate
import app.tally.security.LockGate
import app.tally.ui.home.HomeViewModel
import app.tally.ui.lock.LedgerLockScreen
import app.tally.ui.lock.LockScreen
import app.tally.ui.lock.PinSetupScreen
import app.tally.ui.manage.CategoryManageScreen
import app.tally.ui.manage.CategoryManageViewModel
import app.tally.ui.manage.GuideScreen
import app.tally.ui.manage.TagManageScreen
import app.tally.ui.manage.TagManageViewModel
import app.tally.ui.pending.PendingScreen
import app.tally.ui.pending.PendingViewModel
import app.tally.ui.record.RecordScreen
import app.tally.ui.record.RecordViewModel
import app.tally.ui.recurring.RecurringScreen
import app.tally.ui.recurring.RecurringViewModel
import androidx.compose.foundation.lazy.rememberLazyListState
import app.tally.ui.report.OnLaterChange
import app.tally.ui.report.ReportListScreen
import app.tally.ui.report.ReportScreen
import app.tally.ui.report.ReportViewModel
import app.tally.ui.settings.RatesScreen
import app.tally.ui.settings.SettingsItem
import app.tally.ui.settings.SettingsScreen
import app.tally.ui.settings.SettingsViewModel
import app.tally.ui.settings.WipeViewModel
import app.tally.ui.theme.TallyTheme
import java.time.Instant
import kotlinx.coroutines.launch
import androidx.compose.runtime.key
import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerPalette
import app.tally.core.ledger.LedgerDeleteResult
import app.tally.core.ledger.LedgerType
import app.tally.data.meta.Ledger
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerHub
import app.tally.ui.invest.InvestExportScreen
import app.tally.ui.invest.InvestExportViewModel
import app.tally.ui.invest.InvestHome
import app.tally.ui.invest.ScanInbox
import app.tally.ui.invest.rememberScanEntry
import app.tally.ui.invest.scanCacheDir
import app.tally.ui.ledger.DamagedLedgerScreen
import app.tally.ui.ledger.DamagedTargetScreen
import app.tally.ui.ledger.LedgerNameButton
import app.tally.ui.ledger.LedgerPanel
import app.tally.ui.ledger.LedgerManageScreen
import app.tally.ui.ledger.NewLedgerForm
import app.tally.ui.ledger.NewLedgerScreen
import app.tally.ui.ledger.message
import app.tally.data.meta.LedgerCreateResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val HOME = "home"
private const val REPORT = "report"
private const val RATES = "rates"
private const val RECORD = "record"
private const val SETTINGS = "settings"
private const val CATEGORIES = "categories"
private const val TAGS = "tags"
private const val GUIDE = "guide"
private const val EXPORT = "export"
private const val BACKUP = "backup"
private const val LOCK_SETUP = "lockSetup"
private const val SEARCH = "search"
private const val TAG_VIEW = "tagView"
private const val BUDGET = "budget"
private const val RECURRING = "recurring"
private const val REPORT_LIST = "reportList"
private const val PENDING = "pending"
private const val AUTO_RECORD = "autoRecord"
private const val NEW_LEDGER = "newLedger"
private const val MANAGE_LEDGERS = "manageLedgers"

/** 返回时去哪：子页面回到进来的页签，报表、预算和设置回记账页。记一笔页另算（回到打开它的页面）。 */
private fun parentOf(route: String): String = when (route) {
    REPORT_LIST, TAG_VIEW -> REPORT
    RECURRING, AUTO_RECORD, CATEGORIES, TAGS, RATES, GUIDE, EXPORT, BACKUP, LOCK_SETUP -> SETTINGS
    else -> HOME
}

/**
 * 整个 App 的界面。外层跟着账本中心（[LedgerHub]）走：主色、底栏都按当前账本；换账本时，账本里的全部页面
 * （连同它们的界面状态，key 都带账本 id）按新账本整体重建，不会拿着旧账本（可能已经关掉）的库。
 * 收支账本：底部导航“记账 / 报表 / 记一笔 / 预算 / 设置”。记账页进搜索、待确认；报表页进记录列表、按标签查看；
 * 预算页签每次进入都重新读，没保存的输入丢掉；锁屏再解锁不算离开。设置页进周期账、自动记账、分类管理、标签管理、汇率、记账说明、导出 CSV、备份与恢复。用简单的状态切换页面，不引入导航库。
 * 投资账本（PRD F12）：底栏“总览 / 流水 / ＋ / 兑换 / 设置”，页面都在 [InvestHome]。
 * 首页左上角是账本名，点它打开“我的账本”切换账本。
 * 当前账本的库读不出来时只画说明页（[DamagedLedgerScreen]），还能换账本和从备份恢复。
 * 整机恢复的确认框、进度层和结果提示画在账本之外，账本换掉时不跟着重建。
 * 每次进入记账页算一次新的“会话”（session），记账页据此重新开始填写。
 * 记一笔页做完或返回时回到打开它的页面（四个页签之一、搜索、按标签查看或报表的记录列表）。
 * 开着应用锁时，锁住期间只画锁屏，其他页面（包括账本名）都不画（解锁后回到原来的页面）。应用锁全 App 一把，换账本不开锁也不上锁。
 * 投资账本开着账本密码（F22）时，应用锁解开后还要过它的锁页（[LedgerLockLayer]），这期间这本账本的页面一样都不画。
 * [recordRequested] 为真（桌面小部件“记一笔”）时先切到“自动记账和小部件记到”的那本（没有收支账本就不切、不去记账页），
 * 再到新的记账页，处理后调用 [onRecordRequestHandled]。
 */
@Composable
fun TallyApp(
    container: AppContainer,
    recordRequested: Boolean = false,
    onRecordRequestHandled: () -> Unit = {},
) {
    val hub = container.hub
    val ledger by hub.current.collectAsStateWithLifecycle()
    val ledgers by hub.ledgerList.collectAsStateWithLifecycle()
    val row = ledgers.firstOrNull { it.id == ledger.id } ?: placeholderRow(ledger.id)
    // 小部件要去记账的那本账本的 id；那本成了当前账本、它的页面建好后才打开记账页
    var recordFor by rememberSaveable { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(recordRequested) {
        if (recordRequested) {
            recordFor = hub.switchToTarget()
            onRecordRequestHandled()
        }
    }
    // 整机备份和恢复放在账本之外：恢复会换掉全部账本、整块重建下面的页面，恢复本身和结果提示要留得住
    val resolver = LocalContext.current.applicationContext.contentResolver
    val backup = viewModel(key = "appBackup") {
        AppBackupViewModel(hub, AppBackupFiles(hub, resolver) { DocumentsContract.deleteDocument(resolver, it) }) { container.autoBackupFolder(resolver, it) }
    }
    // 打开 App、回到前台时试一次自动备份（F21-10）；锁屏挡着也做。整个进程回到前台才算，转屏不算
    DisposableEffect(backup) {
        val process = ProcessLifecycleOwner.get().lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) backup.autoBackupIfDue() }
        process.addObserver(observer)
        onDispose { process.removeObserver(observer) }
    }
    // 投资账本密码（F22）：读一次哪些账本开着密码（重复调用不重读）；锁页面另画
    LaunchedEffect(hub.ledgerLock) { hub.ledgerLock.load() }
    val backupPickers = rememberBackupPickers(backup, hub.appLock, hub.ledgerLock)
    val backupState by backup.state.collectAsStateWithLifecycle()
    val gate by hub.appLock.gate.collectAsStateWithLifecycle()
    // 分享进来的图片：先定记到哪本投资账本（锁着时也先切好，解锁后才认图）
    val inbox = viewModel { ScanInbox(createSavedStateHandle()) }
    val context = LocalContext.current.applicationContext
    LaunchedEffect(inbox.shared) {
        val uris = inbox.shared ?: return@LaunchedEffect
        var target: Long? = null
        if (!succeeded { target = hub.switchForShare() }) {
            toastFailed(context)
        } else if (target == null) {
            withContext(Dispatchers.Main.immediate) {
                Toast.makeText(context, "还没有投资账本，先建一个再分享图片", Toast.LENGTH_LONG).show()
            }
        }
        target?.let { inbox.open(scanCacheDir(context), it, uris) }
        inbox.sharedHandled()
    }
    TallyTheme(accent = LedgerPalette.byKey(row.colorKey)) {
        val onSwitch: (Long) -> Unit = { id -> backup.clear(); scope.launch { hub.switchTo(id) } }
        Box(Modifier.fillMaxSize()) {
            key(ledger.id) {
                if (ledger.damaged) {
                    DamagedLedger(
                        row = row,
                        ledgers = ledgers,
                        lock = hub.appLock,
                        ledgerLock = hub.ledgerLock,
                        backup = backup,
                        pickers = backupPickers,
                        recordNow = recordFor == ledger.id,
                        onRecordOpened = { recordFor = null },
                        onSwitch = onSwitch,
                    )
                } else {
                    LedgerScreens(
                        ledger = ledger,
                        row = row,
                        ledgers = ledgers,
                        hub = hub,
                        backup = backup,
                        backupPickers = backupPickers,
                        recordNow = recordFor == ledger.id,
                        onRecordOpened = { recordFor = null },
                        onSwitch = onSwitch,
                        appScope = scope,
                        inbox = inbox,
                    )
                }
            }
            // 账本密码的锁页（F22）也画在外面，只在应用锁解开以后画：应用锁在前，账本密码在后
            if (gate == LockGate.Unlocked) LedgerLockLayer(hub.ledgerLock, row, ledgers, onSwitch)
            // 锁屏画在按账本重建的那一块外面：小部件进来时账本在后台切换，切完锁屏不能重建，否则已输的几位会丢
            AppLockLayer(hub.appLock)
            if (backupState.restoring) RestoringLayer()
        }
        if (gate == LockGate.Unlocked) {
            backupState.askPasswordFor?.let { BackupPasswordDialog(backupState.passwordError, backup::submitPassword, backup::cancelPassword) }
            backupState.pending?.let { RestoreConfirmDialog(it, hub.zone, backup::confirmRestore, backup::cancelRestore) }
            backupState.result?.let { RestoreResultDialog(it, backup::dismissResult) }
        }
    }
}

/** 应用锁：没解锁时画锁屏（或空白）。全应用只画这一个。 */
@Composable
private fun AppLockLayer(lock: AppLockObserver) {
    LaunchedEffect(lock) { lock.load() }
    val gate by lock.gate.collectAsStateWithLifecycle()
    val activity = LocalContext.current.findFragmentActivity()
    val biometric = remember(activity) { activity?.let(::BiometricGate)?.takeIf { it.isAvailable() } }
    when (gate) {
        LockGate.Loading -> Box(Modifier.fillMaxSize())
        LockGate.Locked -> LockScreen(
            verifyPin = lock::unlockWithPin,
            biometric = biometric,
            onBiometricSuccess = lock::unlockVerified,
            waitRemainingMs = lock::pinWaitRemainingMs,
        )
        LockGate.Unlocked -> Unit
    }
}

/**
 * 投资账本密码（F22）：当前账本锁着时画锁页。还没读完哪些账本开着密码、或闸门还是换账本之前那本的状态时什么都不画
 * （账本的页面这时也不画，见 [unlocked]）。锁页按账本 id 重建：后台换了账本，已输的几位清掉，不会拿去试别的账本。
 */
@Composable
private fun LedgerLockLayer(lock: LedgerLockObserver, row: Ledger, ledgers: List<Ledger>, onSwitch: (Long) -> Unit) {
    val gate by lock.gate.collectAsStateWithLifecycle()
    val g = gate
    if (g !is LedgerGate.Locked || g.id != row.id) return
    key(g.id) {
        var panelOpen by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize()) {
            LedgerLockScreen(
                ledgerName = row.name,
                canSwitch = ledgers.size > 1,
                unlock = lock::unlockWithPin,
                pinWait = lock::pinWait,
                checkAppPin = lock::checkAppPin,
                appPinWait = lock::appPinWait,
                reset = { appPin, pin, confirm -> lock.resetWithAppPin(g.id, appPin, pin, confirm) },
                onSwitch = { panelOpen = true },
            )
            if (panelOpen) {
                BackHandler { panelOpen = false }
                LedgerPanel(
                    ledgers = ledgers,
                    currentId = g.id,
                    canManage = false,
                    onPick = { picked -> panelOpen = false; if (picked != g.id) onSwitch(picked) },
                    onNew = {},
                    onManage = {},
                    onDismiss = { panelOpen = false },
                )
            }
        }
    }
}

/** 账本的页面只在应用锁和这本的账本密码都解开时画；锁屏由 [AppLockLayer]、锁页由 [LedgerLockLayer] 画。 */
@Composable
private fun unlocked(lock: AppLockObserver, ledgerLock: LedgerLockObserver, id: Long): Boolean {
    val gate by lock.gate.collectAsStateWithLifecycle()
    val ledgerGate by ledgerLock.gate.collectAsStateWithLifecycle()
    return gate == LockGate.Unlocked && ledgerContentVisible(id, ledgerGate)
}

/** 当前账本的库读不出来时的全部界面：说明页加换账本的面板。 */
@Composable
private fun DamagedLedger(
    row: Ledger,
    ledgers: List<Ledger>,
    lock: AppLockObserver,
    ledgerLock: LedgerLockObserver,
    backup: AppBackupViewModel,
    pickers: BackupPickers,
    recordNow: Boolean,
    onRecordOpened: () -> Unit,
    onSwitch: (Long) -> Unit,
) {
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    // 小部件要记到这本：记不了，就停在说明页
    LaunchedEffect(recordNow) { if (recordNow) onRecordOpened() }
    if (!unlocked(lock, ledgerLock, row.id)) return
    val state by backup.state.collectAsStateWithLifecycle()
    BackHandler(enabled = panelOpen) { panelOpen = false }
    Box(Modifier.fillMaxSize()) {
        DamagedLedgerScreen(
            ledger = row,
            status = state.backupStatus,
            busy = state.busy,
            onSwitch = { panelOpen = true },
            onRestore = pickers.openBackup,
        )
        if (panelOpen) {
            LedgerPanel(
                ledgers = ledgers,
                currentId = row.id,
                canManage = false,
                onPick = { picked -> panelOpen = false; if (picked != row.id) onSwitch(picked) },
                onNew = {},
                onManage = {},
                onDismiss = { panelOpen = false },
            )
        }
    }
}

/** 登记表还没读到这本时（不会长久）先这样显示：收支账本、默认颜色。 */
private fun placeholderRow(id: Long) = LedgerDefaults.seed.let { Ledger(id, it.name, it.type, it.colorKey, it.iconKey, 0) }

/** 一本账本的全部页面。[ledger] 换了，整个这一块（含 ViewModel 的 key）都换成新账本的。 */
@Composable
private fun LedgerScreens(
    ledger: LedgerContainer,
    row: Ledger,
    ledgers: List<Ledger>,
    hub: LedgerHub,
    backup: AppBackupViewModel,
    backupPickers: BackupPickers,
    recordNow: Boolean,
    onRecordOpened: () -> Unit,
    onSwitch: (Long) -> Unit,
    appScope: CoroutineScope,
    inbox: ScanInbox,
) {
    val l = ledger
    val id = l.id
    // 投资账本的界面状态（停在哪页、记一笔页开着没有）：锁屏、新建和管理账本页盖住它时先存着，回来接着用
    val investState = rememberSaveableStateHolder()
    var route by rememberSaveable { mutableStateOf(HOME) }
    var editId by rememberSaveable { mutableStateOf<Long?>(null) }
    var presetCategoryId by rememberSaveable { mutableStateOf<Long?>(null) }
    var session by rememberSaveable { mutableIntStateOf(0) }
    var recordFrom by rememberSaveable { mutableStateOf(HOME) }
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    // 从首页的备份提醒进的备份页，返回回首页（F21-6）；从设置进的回设置
    var backupFromHome by rememberSaveable { mutableStateOf(false) }
    // 投资账本没有收支那样的设置路由：从备份页、导出页返回到它的主页面（停在原来的“设置”页签）
    val goBack = {
        route = when {
            route == BACKUP && backupFromHome -> HOME
            (route == BACKUP || route == EXPORT) && row.type == LedgerType.INVESTMENT -> HOME
            else -> parentOf(route)
        }
    }
    // 首页、投资总览上的备份提醒（F21-6、F21-7）：页面出现时读一次上次备份时间，读到之前不出
    val backupUi by backup.state.collectAsStateWithLifecycle()
    val reminder = backupReminder(backupUi, l.clock(), l.zone)
    val openBackupFromHome = { backup.clear(); backup.refreshLastBackup(); backupFromHome = true; route = BACKUP }
    val leaveRecord = { route = recordFrom }
    // 每次重新进一个带表单的页面都换一个没用过的会话号（见 FormSessions）
    val newSession = { session = FormSessions.next(session) }
    val openRecord = { entry: Long?, from: String -> editId = entry; presetCategoryId = null; recordFrom = from; newSession(); route = RECORD }
    val searchVm = viewModel(key = "search-$id") { SearchViewModel(l.stats, l.entries, l.db, l.zone) }
    val tagViewVm = viewModel(key = "tagView-$id") { TagViewViewModel(l.stats, l.entries, l.tags, l.db, l.zone) }
    // 记账页和报表“月”看同一个月
    val months = viewModel(key = "months-$id") { MonthSelection(l.clock, l.zone) }
    val reportVm = viewModel(key = "report-$id") { ReportViewModel(l.stats, l.db, l.clock, l.zone, months) }
    // 从记录列表回到报表时停在原来滚到的地方
    val reportScroll = rememberLazyListState()
    // 记录列表改完一笔、解锁回来时也停在原处；新点开一组时回到顶部
    val reportListScroll = rememberLazyListState()
    // 从桌面小部件进来：开始一次新的记账。放在锁屏判断之前，锁着时也先记下目的地，解锁后就是记账页。
    LaunchedEffect(recordNow) {
        if (recordNow) {
            openRecord(null, HOME)
            onRecordOpened()
        }
    }
    val lock = hub.appLock
    val lockEnabled by lock.enabled.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // 关应用锁被拒（开着投资账本密码，F22-5）：开关保持开着，下面写一句；换页、重开设置后不再显示
    var lockRefused by remember(id, route) { mutableStateOf(false) }
    val lockNote = if (lockRefused && lockEnabled) LOCK_REFUSED else null
    val onLockChange: (Boolean) -> Unit = { on ->
        if (on) {
            route = LOCK_SETUP
        } else {
            scope.launch { if (!lock.disable() && hub.ledgerPins?.anyOn() == true) lockRefused = true }
        }
    }
    // 管理账本页：哪几本开着账本密码（删它们要先输密码，F22-6）
    val lockedIds by produceState(emptySet<Long>(), ledgers, route) {
        value = ledgers.filter { hub.ledgerLock.isEnabled(it.id) }.map { it.id }.toSet()
    }
    // 文件选择的结果要在锁屏判断之前接（锁着时只记下，解锁后才读写）
    val resolver = LocalContext.current.applicationContext.contentResolver
    val files = viewModel(key = "files-$id") {
        FileTaskViewModel(ExportRepository(l.db, resolver, l.zone), l.zone)
    }
    val pickers = rememberFilePickers(files, lock, hub.ledgerLock)
    val investFiles = viewModel(key = "investFiles-$id") {
        InvestExportViewModel(InvestExportRepository(l.db, resolver, l.zone))
    }
    val investPickers = rememberInvestPickers(investFiles, lock, hub.ledgerLock)
    val scan = rememberScanEntry(inbox, id, hub.ledgerLock)
    // 有图要核对时回到投资账本的主页面（核对页画在那里）
    LaunchedEffect(scan.request?.session) {
        if (scan.request != null) {
            route = HOME
            panelOpen = false
        }
    }
    // 改登记表（调顺序、删、选目标账本）失败时弹一句话，不闪退
    val appContext = LocalContext.current.applicationContext
    val attempt: (suspend () -> Unit) -> Unit = { block -> appScope.launch { if (!succeeded(block)) toastFailed(appContext) } }
    // 设置页“自动记账和小部件记到”现在记到哪本：进设置、账本列表变了、刚选过都重新读
    var targetVersion by remember { mutableIntStateOf(0) }
    val targetId by produceState<Long?>(null, session, ledgers, targetVersion) { value = hub.targetId() }

    if (!unlocked(lock, hub.ledgerLock, id)) return

    BackHandler(enabled = route != HOME && !panelOpen, onBack = { if (route == RECORD) leaveRecord() else goBack() })
    BackHandler(enabled = panelOpen, onBack = { panelOpen = false })

    val ledgerButton: @Composable () -> Unit = { LedgerNameButton(row, onClick = { panelOpen = true }) }

    val backupPage: @Composable () -> Unit = {
        val today = remember(l) { Instant.ofEpochMilli(l.clock()).atZone(l.zone).toLocalDate() }
        BackupScreen(backup, backupPickers, today = today, onBack = goBack, ledgerName = row.name, nowMillis = l.clock(), zone = l.zone)
    }

    Box(Modifier.fillMaxSize()) {
        when {
            // 新建、改、删在外层（不随账本重建）的协程里做：删当前账本或切到新账本时这一块会整体换掉，不能把做到一半的事一起取消
            route == NEW_LEDGER -> NewLedgerScreen(
                onCreate = { form, done -> appScope.launch { done(createAndSwitch(hub, form)) } },
                onBack = goBack,
            )
            route == MANAGE_LEDGERS -> LedgerManageScreen(
                ledgers = ledgers,
                onMove = { moved, to -> attempt { hub.move(moved, to) } },
                onEdit = { edited, name, icon, color, done ->
                    appScope.launch {
                        var message: String? = null
                        if (!succeeded { message = hub.edit(edited, name, icon, color)?.message() }) message = WRITE_FAILED
                        done(message)
                    }
                },
                onDelete = { deleted, pin, done ->
                    appScope.launch {
                        var result: LedgerDeleteResult? = null
                        if (!succeeded { result = hub.delete(deleted, pin) }) toastFailed(appContext)
                        withContext(Dispatchers.Main.immediate) { done(result) }
                    }
                },
                onBack = goBack,
                lockedIds = lockedIds,
            )
            row.type == LedgerType.INVESTMENT && route == BACKUP -> backupPage()
            row.type == LedgerType.INVESTMENT && route == EXPORT -> {
                val today = remember(l) { Instant.ofEpochMilli(l.clock()).atZone(l.zone).toLocalDate() }
                InvestExportScreen(investFiles, investPickers, today = today, onBack = goBack, ledgerName = row.name)
            }
            // 设完或取消都回 HOME 路由：投资账本的“设置”页签由它自己记着，回来还在设置页
            row.type == LedgerType.INVESTMENT && route == LOCK_SETUP -> PinSetupScreen(
                onDone = { pin -> scope.launch { lock.enable(pin); route = HOME } },
                onCancel = { route = HOME },
            )
            row.type == LedgerType.INVESTMENT -> investState.SaveableStateProvider("invest") {
                LaunchedEffect(Unit) { backup.refreshLastBackup() }
                InvestHome(
                    l,
                    ledgerButton,
                    backEnabled = !panelOpen,
                    onBackup = { backup.clear(); backup.refreshLastBackup(); backupFromHome = false; route = BACKUP },
                    onExport = { investFiles.clear(); route = EXPORT },
                    ledgerName = row.name,
                    lockEnabled = lockEnabled,
                    onLockChange = onLockChange,
                    lockNote = lockNote,
                    scan = scan,
                    backupReminder = reminder,
                    ledgerLock = hub.ledgerLock,
                )
            }
            else -> {
                val wipeVm = viewModel(key = "wipe-$id") { WipeViewModel { l.wipe.clearEntries() } }
                val bottomBar: @Composable (Tab) -> Unit = { current ->
                    TallyBottomBar(
                        current = current,
                        onTab = { tab ->
                            if (tab != current) {
                                route = when (tab) {
                                    Tab.BOOK -> HOME
                                    Tab.REPORT -> REPORT
                                    Tab.BUDGET -> { newSession(); BUDGET }
                                    Tab.SETTINGS -> { newSession(); SETTINGS }
                                }
                            }
                        },
                        onAdd = { openRecord(null, route) },
                    )
                }

                when (route) {
                    RECORD -> {
                        val vm = viewModel(key = "record-$id") {
                            RecordViewModel(l.entries, l.tags, l.settings, l.db, l.clock, l.zone)
                        }
                        RecordScreen(
                            vm,
                            session = session,
                            editId = editId,
                            zone = l.zone,
                            onDone = leaveRecord,
                            presetCategoryId = presetCategoryId,
                        )
                    }
                    SETTINGS -> SettingsScreen(
                        wipeVm,
                        targetChoices = ledgers.filter { it.type == LedgerType.CASHBOOK },
                        targetId = targetId,
                        onTarget = { chosen -> attempt { hub.setTarget(chosen); targetVersion++ } },
                        ledgerName = row.name,
                        session = session,
                        lockEnabled = lockEnabled,
                        onLockChange = onLockChange,
                    lockNote = lockNote,
                        onOpen = { item ->
                            route = when (item) {
                                SettingsItem.RECURRING -> { newSession(); RECURRING }
                                SettingsItem.AUTO_RECORD -> { newSession(); AUTO_RECORD }
                                SettingsItem.CATEGORIES -> CATEGORIES
                                SettingsItem.TAGS -> TAGS
                                SettingsItem.RATES -> { newSession(); RATES }
                                SettingsItem.GUIDE -> GUIDE
                                SettingsItem.EXPORT -> { files.clear(); EXPORT }
                                SettingsItem.BACKUP -> { backup.clear(); backup.refreshLastBackup(); backupFromHome = false; BACKUP }
                            }
                        },
                        bottomBar = { bottomBar(Tab.SETTINGS) },
                    )
                    RATES -> {
                        val vm = viewModel(key = "settings-$id") {
                            SettingsViewModel(l.settings, onRatesSaved = { l.recurring.runCatchUp() })
                        }
                        RatesScreen(vm, session = session, onDone = goBack)
                    }
                    LOCK_SETUP -> PinSetupScreen(
                        onDone = { pin -> scope.launch { lock.enable(pin); route = SETTINGS } },
                        onCancel = { route = SETTINGS },
                    )
                    PENDING -> {
                        val vm = viewModel(key = "pending-$id") { PendingViewModel(l.notifications, l.categories) }
                        // 开着时又进来通知、或后台记了周期账（影响“可能已经记过”）就重新读
                        val notified by l.notificationIntake.changes.collectAsStateWithLifecycle()
                        LaunchedEffect(notified) { vm.refresh() }
                        l.automation?.let { automation ->
                            val recorded by automation.recorded.collectAsStateWithLifecycle()
                            LaunchedEffect(recorded) { vm.refresh() }
                        }
                        PendingScreen(vm, session = session, zone = l.zone, onBack = goBack)
                    }
                    AUTO_RECORD -> {
                        // 改的是“自动记账和小部件记到”那本的开关（决策 12），不一定是当前账本；每次进来现选
                        val target by produceState<LedgerContainer?>(null, session) { value = hub.targetContainer() ?: l }
                        val t = target
                        if (t == null) {
                            Box(Modifier.fillMaxSize())
                        } else if (t.damaged) {
                            // 记到的那本读不出来：不建它的 ViewModel，一行都不读
                            DamagedTargetScreen(ledgers.firstOrNull { it.id == t.id }?.name ?: row.name, onBack = goBack)
                        } else {
                            val vm = viewModel(key = "autoRecord-$id-${t.id}") { AutoRecordViewModel(t.notifications, t.categories) }
                            // 开着时又进来通知（比如多了一条没认出的）就重新读
                            val notified by t.notificationIntake.changes.collectAsStateWithLifecycle()
                            LaunchedEffect(notified) { vm.refresh() }
                            val targetName = ledgers.firstOrNull { it.id == t.id }?.name ?: row.name
                            AutoRecordScreen(vm, session = session, zone = t.zone, onBack = goBack, targetName = targetName)
                        }
                    }
                    BUDGET -> {
                        val vm = viewModel(key = "budget-$id") { BudgetViewModel(l.budgets, l.categories) }
                        BudgetScreen(vm, session = session, bottomBar = { bottomBar(Tab.BUDGET) })
                    }
                    RECURRING -> {
                        val vm = viewModel(key = "recurring-$id") {
                            RecurringViewModel(l.recurring, l.db, l.settings, l.clock, l.zone)
                        }
                        // 后台刚记上时，开着的列表跟着更新下次日期
                        l.automation?.let { automation ->
                            val recorded by automation.recorded.collectAsStateWithLifecycle()
                            LaunchedEffect(recorded) { vm.refresh() }
                        }
                        RecurringScreen(vm, session = session, onBack = goBack)
                    }
                    CATEGORIES -> {
                        val vm = viewModel(key = "categories-$id") { CategoryManageViewModel(l.categories) }
                        CategoryManageScreen(vm, onBack = goBack)
                    }
                    TAGS -> {
                        val vm = viewModel(key = "tags-$id") { TagManageViewModel(l.tags) }
                        TagManageScreen(vm, onBack = goBack)
                    }
                    GUIDE -> GuideScreen(onBack = goBack)
                    SEARCH -> SearchScreen(searchVm, zone = l.zone, onOpen = { openRecord(it, SEARCH) }, onBack = goBack)
                    TAG_VIEW -> TagViewScreen(tagViewVm, zone = l.zone, onOpen = { openRecord(it, TAG_VIEW) }, onBack = goBack)
                    EXPORT -> {
                        val today = remember(l) { Instant.ofEpochMilli(l.clock()).atZone(l.zone).toLocalDate() }
                        ExportScreen(files, pickers, today = today, onBack = goBack, ledgerName = row.name)
                    }
                    BACKUP -> backupPage()
                    REPORT, REPORT_LIST -> {
                        // 开着时后台记了周期账、或通知直接记上账，就重新读
                        // 进页面时页面自己会读一次，这里只管之后的变化
                        l.automation?.let { OnLaterChange(it.recorded, reportVm::refresh) }
                        OnLaterChange(l.notificationIntake.changes, reportVm::refresh)
                        // 进程被系统收掉后重建时不知道原来看的是哪一组，回到报表
                        val reportState by reportVm.state.collectAsStateWithLifecycle()
                        if (route == REPORT_LIST && reportState.drill != null) {
                            ReportListScreen(reportVm, scroll = reportListScroll, onOpen = { openRecord(it, REPORT_LIST) }, onBack = goBack)
                        } else {
                            LaunchedEffect(route) { if (route == REPORT_LIST) route = REPORT }
                            ReportScreen(
                                reportVm,
                                scroll = reportScroll,
                                onTagView = { tagViewVm.reset(); route = TAG_VIEW },
                                onOpen = { openRecord(it, REPORT) },
                                onDrill = { reportVm.open(it); reportListScroll.requestScrollToItem(0); route = REPORT_LIST },
                                bottomBar = { bottomBar(Tab.REPORT) },
                            )
                        }
                    }
                    else -> {
                        val vm = viewModel(key = "home-$id") {
                            HomeViewModel(
                                l.stats, l.entries, l.db, l.clock, l.zone,
                                l.budgets, l.notifications, months,
                            )
                        }
                        // 后台刚记上周期账时，开着的记账页重新读一次
                        l.automation?.let { automation ->
                            val recorded by automation.recorded.collectAsStateWithLifecycle()
                            LaunchedEffect(recorded) { vm.refresh() }
                        }
                        // 通知进来后（直接记账或多了待确认）也重新读
                        val notified by l.notificationIntake.changes.collectAsStateWithLifecycle()
                        LaunchedEffect(notified) { vm.refresh() }
                        LaunchedEffect(Unit) { backup.refreshLastBackup() }
                        HomeScreen(
                            vm,
                            zone = l.zone,
                            onOpen = { openRecord(it, HOME) },
                            onSearch = { searchVm.reset(); route = SEARCH },
                            onQuickAdd = { openRecord(null, HOME); presetCategoryId = it },
                            onPending = { newSession(); route = PENDING },
                            bottomBar = { bottomBar(Tab.BOOK) },
                            ledgerButton = ledgerButton,
                            backupReminder = reminder,
                            onBackup = openBackupFromHome,
                        )
                    }
                }
            }
        }
        if (panelOpen) {
            LedgerPanel(
                ledgers = ledgers,
                currentId = id,
                canManage = hub.canManage,
                onPick = { picked -> panelOpen = false; if (picked != id) onSwitch(picked) },
                onNew = { panelOpen = false; route = NEW_LEDGER },
                onManage = { panelOpen = false; route = MANAGE_LEDGERS },
                onDismiss = { panelOpen = false },
            )
        }
    }
}

/**
 * 新建账本页的“创建”：建好就切过去（决策 3：hub 只建不切，页面再切），返回 null；
 * 名字不行返回给用户看的话，什么都不建；建库出错返回“没建成”的话（hub 已经把半成品收拾掉）。
 */
private suspend fun createAndSwitch(hub: LedgerHub, form: NewLedgerForm): String? = try {
    val base = if (form.type == LedgerType.INVESTMENT) form.baseCurrency else null
    when (val result = hub.create(form.type, form.name, form.iconKey, form.colorKey, base)) {
        is LedgerCreateResult.Created -> { hub.switchTo(result.id); null }
        is LedgerCreateResult.Rejected -> result.reason.message() ?: "名字不能用"
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    "没建成，请再试一次"
}

/** 改账本登记表没成功时给用户看的话。 */
private const val WRITE_FAILED = "操作没成功，请重试"

/** 开着投资账本密码时关应用锁（F22-5）。 */
private const val LOCK_REFUSED = "先关掉投资账本密码"

/** 做 [block]；出错（比如 meta.db 写不进）返回 false，不让异常把 App 弄崩。取消照常往外抛。 */
private suspend fun succeeded(block: suspend () -> Unit): Boolean = try {
    block()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
}

/** 弹“操作没成功”（总在界面线程上弹）。 */
private suspend fun toastFailed(context: Context) = withContext(Dispatchers.Main.immediate) {
    Toast.makeText(context, WRITE_FAILED, Toast.LENGTH_SHORT).show()
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
