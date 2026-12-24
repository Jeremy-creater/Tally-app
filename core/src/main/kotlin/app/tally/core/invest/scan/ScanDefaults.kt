package app.tally.core.invest.scan

import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestInputError
import app.tally.core.money.MoneyResult
import java.time.LocalTime
import java.util.Locale

/** 一个组合的图片识别默认值（F20-23）。null = 没填。 */
data class ScanDefaults(val feeMinor: Long? = null, val time: LocalTime? = null)

/** 手续费输入框的解析结果。 */
sealed interface FeeInput {
    /** [feeMinor] 为 null = 没填。 */
    data class Ok(val feeMinor: Long?) : FeeInput

    data class Rejected(val error: InvestInputError) : FeeInput
}

/** 默认值的存储文本和输入解析。读不懂的存储值当没填。 */
object ScanDefaultsCodec {
    private val FEE = Regex("[0-9]+")
    private val TIME = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

    /** 整数分文本。 */
    fun encodeFee(feeMinor: Long): String = feeMinor.toString()

    fun decodeFee(stored: String?): Long? =
        stored?.takeIf(FEE::matches)?.toLongOrNull()?.takeIf { it <= FeeParser.MAX_MINOR }

    /** "HH:mm"，秒舍掉。 */
    fun encodeTime(time: LocalTime): String = "%02d:%02d".format(Locale.ROOT, time.hour, time.minute)

    fun decodeTime(stored: String?): LocalTime? = stored?.takeIf(TIME::matches)?.let(LocalTime::parse)

    /** 空白是没填（不是 0）；其余和记一笔的手续费同一套规则。 */
    fun parseFeeInput(text: String): FeeInput {
        if (text.isBlank()) return FeeInput.Ok(null)
        return when (val r = FeeParser.parse(text)) {
            is MoneyResult.Ok -> FeeInput.Ok(r.value)
            is MoneyResult.Err -> FeeInput.Rejected(r.error)
        }
    }
}
