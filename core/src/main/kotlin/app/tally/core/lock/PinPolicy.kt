package app.tally.core.lock

/** 应用锁密码规则：正好 6 位 ASCII 数字（0–9）。全角数字、其他文字的数字、空格都不算。 */
object PinPolicy {
    const val LENGTH = 6

    fun isValid(pin: String): Boolean = pin.length == LENGTH && pin.all { it in '0'..'9' }
}
