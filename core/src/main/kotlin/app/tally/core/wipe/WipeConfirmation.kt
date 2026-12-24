package app.tally.core.wipe

/**
 * 一键清空的两步确认（纯逻辑，界面只照着它显示）。
 *
 * - [Idle]：还没开始。只有 [confirmFirst]（第一步点“继续”）能往前走；这时输入什么都不算。
 * - [FirstConfirmed]：第一步已确认，等用户输入 [PHRASE]。
 * - [Ready]：最近一次输入去掉首尾空白（含全角空格）正好是 [PHRASE]，可以清空。再改成别的文字会退回 [FirstConfirmed]。
 * - 任何状态下 [cancel] 都回到 [Idle]，下次要从第一步重来。
 */
sealed interface WipeConfirmation {
    data object Idle : WipeConfirmation
    data object FirstConfirmed : WipeConfirmation
    data object Ready : WipeConfirmation

    fun confirmFirst(): WipeConfirmation = if (this == Idle) FirstConfirmed else this

    fun submit(text: String): WipeConfirmation = when {
        this == Idle -> Idle
        text.trim() == PHRASE -> Ready
        else -> FirstConfirmed
    }

    fun cancel(): WipeConfirmation = Idle

    companion object {
        const val PHRASE = "清空"
    }
}
