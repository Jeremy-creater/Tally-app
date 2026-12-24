package app.tally.core.lock

/** 设投资账本密码的检查结果。 */
sealed interface LedgerPinSetupResult {
    data object Ok : LedgerPinSetupResult
    data object Invalid : LedgerPinSetupResult
    data object Mismatch : LedgerPinSetupResult
    data object SameAsAppPin : LedgerPinSetupResult
    data object AppLockOff : LedgerPinSetupResult
}

/**
 * 设投资账本密码时的检查，按固定顺序返回第一个不满足的：
 * 应用锁没开 → 不是 6 位 ASCII 数字（只看 [pin]）→ 两次不一致 → 和应用锁密码相同。
 * “是否和应用锁密码相同”由调用方比对哈希后传入 [matchesAppPin]。
 */
object LedgerPinSetup {
    fun validate(pin: String, confirm: String, matchesAppPin: Boolean, appLockOn: Boolean): LedgerPinSetupResult = when {
        !appLockOn -> LedgerPinSetupResult.AppLockOff
        !PinPolicy.isValid(pin) -> LedgerPinSetupResult.Invalid
        confirm != pin -> LedgerPinSetupResult.Mismatch
        matchesAppPin -> LedgerPinSetupResult.SameAsAppPin
        else -> LedgerPinSetupResult.Ok
    }
}
