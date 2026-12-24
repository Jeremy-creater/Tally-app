package app.tally.core.invest

/** 一个标的的名字和代码（代码可以没有），查重和移动时用。 */
data class SecurityKey(val id: Long, val name: String, val code: String?)

/** 一个组合：id 和币种，移动标的时用。 */
data class PortfolioRef(val id: Long, val currency: InvestCurrency)

sealed interface SecurityNameResult {
    data class Ok(val name: String) : SecurityNameResult
    data object NameBlank : SecurityNameResult
    data object NameTooLong : SecurityNameResult
    data object NameDuplicate : SecurityNameResult
}

sealed interface SecurityCodeResult {
    /** 去掉首尾空白后的代码；没填是 null。 */
    data class Ok(val code: String?) : SecurityCodeResult
    data object CodeTooLong : SecurityCodeResult
    data object CodeDuplicate : SecurityCodeResult
}

/** 把标的移到另一个组合能不能移（D10）。 */
sealed interface SecurityMoveResult {
    data object Ok : SecurityMoveResult

    /** 标的有交易，只能移到同币种的组合。 */
    data class CurrencyMismatch(val from: InvestCurrency, val to: InvestCurrency) : SecurityMoveResult

    /** 目标组合里已有同名标的（不分大小写）。 */
    data object NameClash : SecurityMoveResult

    /** 目标组合里已有同代码的标的（不分大小写；没填代码的不算）。 */
    data object CodeClash : SecurityMoveResult
}

/** 标的的规则（PRD F12-11）。 */
object SecurityRules {
    const val NAME_MAX: Int = 20
    const val CODE_MAX: Int = 16

    /** 名称必填，1～20 字。[others] 是同一组合里的标的；[selfId] 是正在改的那个。 */
    fun name(raw: String, others: List<SecurityKey>, selfId: Long? = null): SecurityNameResult =
        when (val r = InvestNames.check(raw, NAME_MAX, others.associate { it.id to it.name }, selfId)) {
            is InvestNameResult.Ok -> SecurityNameResult.Ok(r.name)
            InvestNameResult.Blank -> SecurityNameResult.NameBlank
            InvestNameResult.TooLong -> SecurityNameResult.NameTooLong
            InvestNameResult.Duplicate -> SecurityNameResult.NameDuplicate
        }

    /** 代码可不填（→ null），最多 16 字；没填的代码互相不算重复。 */
    fun code(raw: String, others: List<SecurityKey>, selfId: Long? = null): SecurityCodeResult {
        val code = raw.trim()
        return when {
            code.isEmpty() -> SecurityCodeResult.Ok(null)
            InvestNames.length(code) > CODE_MAX -> SecurityCodeResult.CodeTooLong
            others.any { it.id != selfId && InvestNames.same(code, it.code) } -> SecurityCodeResult.CodeDuplicate
            else -> SecurityCodeResult.Ok(code)
        }
    }

    /**
     * 把 [security] 从 [from] 移到 [to]（D10）。移回自己的组合什么都不变 → Ok。
     * 依次检查：有交易时币种必须相同 → CurrencyMismatch；[targetSecurities]（目标组合里的标的）
     * 有同名的 → NameClash；有同代码的（不分大小写，空代码不算）→ CodeClash。
     */
    fun move(
        security: SecurityKey,
        hasTrades: Boolean,
        from: PortfolioRef,
        to: PortfolioRef,
        targetSecurities: List<SecurityKey>,
    ): SecurityMoveResult {
        val others = targetSecurities.filter { it.id != security.id }
        return when {
            from.id == to.id -> SecurityMoveResult.Ok
            hasTrades && from.currency != to.currency -> SecurityMoveResult.CurrencyMismatch(from.currency, to.currency)
            others.any { InvestNames.same(security.name, it.name) } -> SecurityMoveResult.NameClash
            others.any { InvestNames.same(security.code, it.code) } -> SecurityMoveResult.CodeClash
            else -> SecurityMoveResult.Ok
        }
    }
}
