package app.tally.core.backup

import app.tally.core.ledger.LedgerDefaults
import app.tally.core.ledger.LedgerType

/** 手机上现有的一本账本（只说名字和类型）。 */
data class PlanLedger(val id: Long, val name: String, val type: LedgerType)

/** 第 1～5 版的备份写到哪里。 */
sealed interface LegacyTarget {
    data class Overwrite(val id: Long) : LegacyTarget
    data class Create(val name: String) : LegacyTarget
}

/** 一条没认出的通知（本机状态，不进备份）。 */
data class LocalUnrecognized(val source: String, val title: String, val text: String, val postedAt: Long)

/** 恢复前手机上的一本账本和它只属于这台手机的东西。[auto] 是 `auto.*` 设置，[seen] 是处理过的通知身份。 */
data class OldLedger(
    val id: Long,
    val name: String,
    val type: LedgerType,
    val auto: Map<String, String> = emptyMap(),
    val seen: Set<String> = emptySet(),
    val unrecognized: List<LocalUnrecognized> = emptyList(),
)

/** 要写进一本新收支账本的本机状态。 */
data class LocalState(
    val auto: Map<String, String>,
    val seen: Set<String>,
    val unrecognized: List<LocalUnrecognized>,
)

/** 恢复时哪本账本对哪本（PRD 的整机恢复规则）。纯函数，不读也不写。 */
object RestorePlanner {
    /**
     * 第 1～5 版的备份只写进一本收支账本，按顺序选：名叫“生活账本”的收支账本；id 是 1 的收支账本；
     * 否则新建一本，名字被别的账本占了就依次试“生活账本-2”“-3”……
     */
    fun legacyTarget(ledgers: List<PlanLedger>): LegacyTarget {
        val seed = LedgerDefaults.seed
        val cashbooks = ledgers.filter { it.type == LedgerType.CASHBOOK }
        val existing = cashbooks.firstOrNull { sameName(it.name, seed.name) } ?: cashbooks.firstOrNull { it.id == seed.id }
        if (existing != null) return LegacyTarget.Overwrite(existing.id)
        var name = seed.name
        var k = 1
        while (ledgers.any { sameName(it.name, name) }) name = "${seed.name}-${++k}"
        return LegacyTarget.Create(name)
    }

    /**
     * 整机恢复时每本新收支账本要带上的本机状态，键是备份里的账本 id。
     * [oldTargetId] 是恢复前**实际生效**的目标账本（按 TargetLedger.resolve 算过的，不是存着的原始值）。
     * - 新目标账本的自动记账开关和没认出的通知一律取自旧目标账本（整体替换，不合并），
     *   这样恢复前后自动记账的行为不变；旧目标没有开关，新目标就没有。
     * - 别的新账本按名字（去首尾空白、不分大小写）对应旧的收支账本取开关。
     * - 处理过的通知身份是所有旧收支账本的并集，每本新账本都带上。
     */
    fun localState(old: List<OldLedger>, oldTargetId: Long?, backup: AppBackup): Map<Long, LocalState> {
        val cashbooks = old.filter { it.type == LedgerType.CASHBOOK }
        val oldTarget = cashbooks.firstOrNull { it.id == oldTargetId }
        val seen = cashbooks.flatMapTo(HashSet()) { it.seen }
        return backup.ledgers.filter { it.type == LedgerType.CASHBOOK }.associate { ledger ->
            ledger.id to if (ledger.id == backup.targetLedgerId) {
                LocalState(oldTarget?.auto.orEmpty(), seen, oldTarget?.unrecognized.orEmpty())
            } else {
                val namesake = cashbooks.firstOrNull { sameName(it.name, ledger.name) }
                LocalState(namesake?.auto.orEmpty(), seen, emptyList())
            }
        }
    }

    private fun sameName(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)
}
