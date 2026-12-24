package app.tally.core.invest

/**
 * 投资账本支持的币种。[code] 存进数据库（组合的币种、`invest.rate.<CODE>`），改名就是数据不兼容。
 * 顺序也是“各币种合计”的显示顺序。所有币种的最小单位都是 2 位小数（分 / cent）。
 */
enum class InvestCurrency(val code: String, val symbol: String, val nameZh: String, val minorDigits: Int) {
    CNY("CNY", "¥", "人民币", 2),
    USD("USD", "$", "美元", 2),
    USDT("USDT", "₮", "USDT", 2),
    USDC("USDC", "USDC ", "USDC", 2),
    HKD("HKD", "HK$", "港币", 2),
    ;

    companion object {
        /** 按存的代码找币种；大小写必须一致，认不出返回 null（不会默认成人民币）。 */
        fun fromCode(code: String): InvestCurrency? = entries.firstOrNull { it.code == code }
    }
}
