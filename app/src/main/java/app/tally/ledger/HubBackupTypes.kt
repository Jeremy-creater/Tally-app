package app.tally.ledger

import app.tally.core.backup.AppBackup

/** 整机备份的结果。 */
sealed interface HubBackup {
    data class Ok(val backup: AppBackup) : HubBackup

    /** 有账本读不出来或内容对不上：整个备份失败。[ledgerName] 是哪一本（说不清是哪本时为 null）。 */
    data class Failed(val ledgerName: String?) : HubBackup
}

/** 整机恢复的结果。除 [Ok] 外手机上的账本一行都没变。 */
sealed interface HubRestore {
    data object Ok : HubRestore
    data object Invalid : HubRestore
    data object Failed : HubRestore

    /** 单账本测试模式放不下这份备份。 */
    data object Unsupported : HubRestore
}

/** 恢复确认框要说的话：[removed] 是将被删掉的账本，[incoming] 是备份里的账本，[legacyTargetName] 是旧版备份写进哪一本。 */
data class RestorePreview(val removed: List<String>, val incoming: List<String>, val legacyTargetName: String?)

/** 恢复走到哪一步（只给测试观察用）。n 从 1 数起。 */
sealed interface RestoreStage {
    data object RowsStaged : RestoreStage
    data class FileCreated(val n: Int) : RestoreStage

    /** 写完、还没读回来比对。 */
    data class LedgerWritten(val n: Int) : RestoreStage
    data object BeforeCommit : RestoreStage
    data object AfterCommit : RestoreStage
    data object Checkpointed : RestoreStage
    data object Switched : RestoreStage
    data class OldDeleted(val n: Int) : RestoreStage
}
