package app.tally.ledger

import app.tally.data.BudgetRepository
import app.tally.data.CategoryRepository
import app.tally.data.EntryRepository
import app.tally.data.NotificationRepository
import app.tally.data.RecurringRepository
import app.tally.data.SettingsRepository
import app.tally.data.StatsRepository
import app.tally.data.TagRepository
import app.tally.data.TallyDatabase
import app.tally.data.WipeRepository
import app.tally.data.invest.InvestRepository
import app.tally.notify.NotificationIntake
import app.tally.recurring.RecurringAutomation
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher

/**
 * 一本账本用到的全部仓库，都挂在这本账本自己的库 [db] 上。
 * 应用锁不在这里：全 App 只有一把锁，由 [LedgerHub] 管（正式运行时放在 meta.db）。
 */
class LedgerContainer(
    val id: Long,
    val db: TallyDatabase,
    val clock: () -> Long,
    val zone: ZoneId,
    computeDispatcher: CoroutineDispatcher,
) {
    /** 全 App 共用的周期账自动处理（[LedgerHub] 打开这本时挂上）；没有安卓环境的测试里是 null。 */
    var automation: RecurringAutomation? = null
        internal set

    /** 库文件读不出来（坏了、版本太新）：切到它时查的。为 true 时界面不读这本的库。 */
    @Volatile
    var damaged: Boolean = false
        internal set

    /** 周期账可能变了：按全部收支账本重定闹钟（不只是这本）。 */
    val onRulesChanged: suspend () -> Unit = { automation?.reschedule() }

    val entries = EntryRepository(db, clock)
    val tags = TagRepository(db)
    val settings = SettingsRepository(db)
    val stats = StatsRepository(db, computeDispatcher)
    val categories = CategoryRepository(db)
    val budgets = BudgetRepository(db)
    val wipe = WipeRepository(db, clock, zone, onRulesChanged)
    val notifications = NotificationRepository(db, clock)

    /** 通知进来走这里；它的 changes 变了表示后台改了数据。 */
    val notificationIntake = NotificationIntake(notifications)
    val recurring = RecurringRepository(db, clock, zone, onRulesChanged)

    /** 投资账本的组合、市场、标的（收支账本里这几张表是空的，界面也不会走到这里）。 */
    val invest = InvestRepository(db, clock, computeDispatcher)
}
