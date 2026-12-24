package app.tally.core.money

object FxConverter {
    private const val MICROS = 1_000_000L

    /** 原币金额（分）× 汇率（百万分之一）→ 人民币分，四舍五入（.5 进位），全程整数。 */
    fun toCnyCents(originalCents: Long, rateMicros: Long): Long {
        require(originalCents in 1..AmountParser.MAX_CENTS) { "originalCents out of range: $originalCents" }
        require(rateMicros in 1..RateParser.MAX_MICROS) { "rateMicros out of range: $rateMicros" }
        val product = Math.multiplyExact(originalCents, rateMicros)
        return (product + MICROS / 2) / MICROS
    }
}
