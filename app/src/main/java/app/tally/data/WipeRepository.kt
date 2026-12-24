package app.tally.data

import androidx.room.withTransaction
import app.tally.core.recurring.RuleEdits
import java.time.ZoneId

/**
 * 一键清空：在一个事务里删掉全部账、账上的标签标记、待确认的账和没认出的通知，别的都不动——
 * 分类、标签、汇率、预算、周期账、商户设置、处理过的通知身份（所以清掉的不会又冒出来）、上次用的分类、
 * 应用锁和自动记账开关照旧。清两次和清一次结果一样。
 * 同一个事务里把每条周期账的游标抬到至少昨天，清掉的账不会被补记又生出来（今天到期还没记的照记）。
 */
class WipeRepository(
    private val db: TallyDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val onRulesChanged: suspend () -> Unit = {},
) {
    suspend fun clearEntries() {
        clearInTransaction()
        onRulesChanged()
    }

    private suspend fun clearInTransaction() = db.withTransaction {
        val today = today(clock, zone)
        for (rule in db.recurringDao().getAll()) {
            db.recurringDao().update(rule.with(RuleEdits.afterWipe(rule.state(), today)))
        }
        val dao = db.backupDao()
        dao.clearEntryTags()
        dao.clearEntries()
        dao.clearPendingPayments()
        dao.clearUnrecognized()
    }
}
