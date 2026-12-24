package app.tally.data.invest

import app.tally.core.invest.BaseSwitchPreview
import app.tally.core.invest.RateChange
import app.tally.core.invest.SwitchRejection

/** 换本位币的结果（PRD F14-1）。 */
sealed interface BaseSwitchResult {
    /** 已换：[changes] 是每个币种汇率的“前 → 后”，[cleared] 是被清空、要重新填的那些。 */
    data class Switched(val changes: List<RateChange>) : BaseSwitchResult {
        val cleared: List<RateChange> get() = changes.filter { it.after == null }
    }

    /** 已经是这个本位币：什么都没改。 */
    data object NoOp : BaseSwitchResult

    /** 不支持的本位币（只支持人民币和美元）或存的汇率有问题：什么都没改。 */
    data class Rejected(val reason: SwitchRejection) : BaseSwitchResult
}

/** 换本位币前的预览（只读，不写库）。 */
sealed interface BaseSwitchPreviewResult {
    data class Preview(val model: BaseSwitchPreview) : BaseSwitchPreviewResult
    data object NoOp : BaseSwitchPreviewResult
    data class Rejected(val reason: SwitchRejection) : BaseSwitchPreviewResult
}
