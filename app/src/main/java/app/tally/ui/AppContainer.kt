package app.tally.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import app.tally.core.lock.BootTime
import app.tally.core.lock.PinHasher
import app.tally.data.AutoBackupFolder
import app.tally.data.DocumentsAutoBackupFolder
import app.tally.data.TallyDatabase
import app.tally.ledger.LedgerContainer
import app.tally.ledger.LedgerHub
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 手工依赖注入：界面需要的仓库都从这里拿。它只是个门面：账本里的仓库都转给 [hub] 的当前账本，
 * 应用锁转给 [hub]（全 App 一把）。
 * - 正式运行（[get]）：hub 打开 meta.db 和当前账本的库。
 * - 测试里 `AppContainer(db, …)`：单账本测试模式，只有传进来的这个库，锁也在它里面；
 *   传固定时钟、时区和迭代次数少的密码哈希。
 */
class AppContainer(val hub: LedgerHub) {
    constructor(
        db: TallyDatabase,
        clock: () -> Long = System::currentTimeMillis,
        zone: ZoneId = ZoneId.systemDefault(),
        pinHasher: PinHasher = PinHasher.default(),
        appContext: Context? = null,
        alarmZone: () -> ZoneId = { zone },
        bootClock: (() -> BootTime)? = null,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) : this(LedgerHub.single(db, clock, zone, pinHasher, appContext, alarmZone, bootClock, computeDispatcher))

    /**
     * 自动备份的文件夹：把记下的地址（tree URI）变成可读写的文件夹（PRD F21-8）。
     * 正式运行走系统的 DocumentsContract；测试换成临时目录。
     */
    var autoBackupFolder: (ContentResolver, String) -> AutoBackupFolder = { resolver, uri -> DocumentsAutoBackupFolder(resolver, Uri.parse(uri)) }

    /** 这次运行里清过拍照缓存没有。 */
    var scanCacheCleaned = false

    /** 当前账本。 */
    val ledger: LedgerContainer get() = hub.current.value

    val db: TallyDatabase get() = ledger.db
    val clock: () -> Long get() = hub.clock
    val zone: ZoneId get() = hub.zone
    val pinHasher: PinHasher get() = hub.pinHasher

    /** 周期账自动处理：全 App 一个，管全部收支账本。 */
    val automation get() = hub.automation
    val onRulesChanged get() = ledger.onRulesChanged
    val entries get() = ledger.entries
    val tags get() = ledger.tags
    val settings get() = ledger.settings
    val stats get() = ledger.stats
    val categories get() = ledger.categories
    val budgets get() = ledger.budgets
    val wipe get() = ledger.wipe
    val notifications get() = ledger.notifications

    /** 监听服务收到的通知走这里：记到“自动记账和小部件记到”的那本（不一定是当前账本）。 */
    val notificationIntake get() = hub.targetIntake
    val recurring get() = ledger.recurring

    /** 应用锁：全 App 一把，不跟着账本走。 */
    val lockSettings get() = hub.lockSettings
    val appLock get() = hub.appLock

    /** 投资账本密码的闸门（F22），跟着当前账本走。 */
    val ledgerLock get() = hub.ledgerLock

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        /** 测试用：让 MainActivity 用注入的容器（内存数据库、假时钟）；传 null 还原。 */
        internal fun install(c: AppContainer?) {
            instance = c
        }

        /** 测试用：[get] 第一次打开账本中心的方式（换成测试时钟、时区）；正式运行就是 [LedgerHub.open]。 */
        internal var openHub: (Context) -> LedgerHub = { LedgerHub.open(it) }

        /** 正式运行的容器；第一次调用时打开 meta.db 和当前账本。打开失败会抛异常，下次调用再试。 */
        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                // 时区给闹钟每次现取：进程活着时用户也可能换时区
                instance ?: AppContainer(openHub(context.applicationContext)).also { instance = it }
            }
    }
}
