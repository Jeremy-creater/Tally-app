package app.tally.core.ledger

/** 账本图标：[key] 存进账本登记表，不能改；[emoji] 是显示用的表情。 */
data class LedgerIcon(val key: String, val emoji: String)

object LedgerIcons {
    val all: List<LedgerIcon> = listOf(
        LedgerIcon("book", "📒"),
        LedgerIcon("chart", "📈"),
        LedgerIcon("wallet", "👛"),
        LedgerIcon("home", "🏠"),
        LedgerIcon("car", "🚗"),
        LedgerIcon("travel", "✈️"),
        LedgerIcon("gift", "🎁"),
        LedgerIcon("baby", "👶"),
        LedgerIcon("pet", "🐾"),
        LedgerIcon("piggy", "🐷"),
        LedgerIcon("money", "💰"),
        LedgerIcon("work", "💼"),
    )

    /** 认不出的 key 显示成账本本子。 */
    val fallback: LedgerIcon = all.first()

    private val byKey = all.associateBy { it.key }

    fun of(key: String): LedgerIcon = byKey[key] ?: fallback
}
