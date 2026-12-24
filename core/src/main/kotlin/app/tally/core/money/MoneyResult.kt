package app.tally.core.money

/** 解析或查询的结果：要么得到一个整数值（分或百万分之一），要么得到一个有类型的错误。 */
sealed interface MoneyResult<out E> {
    data class Ok(val value: Long) : MoneyResult<Nothing>
    data class Err<out E>(val error: E) : MoneyResult<E>
}
