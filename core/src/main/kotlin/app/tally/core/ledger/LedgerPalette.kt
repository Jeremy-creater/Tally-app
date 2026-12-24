package app.tally.core.ledger

/** 一种模式（浅色或深色）下的主色一组：颜色都是 ARGB（0xAARRGGBB）。 */
data class LedgerTones(
    val primary: Long,
    val onPrimary: Long,
    val primaryContainer: Long,
    val onPrimaryContainer: Long,
)

/** 账本可选的一种颜色。[key] 存进账本登记表，是数据格式的一部分，不能改。 */
data class LedgerColor(val key: String, val light: LedgerTones, val dark: LedgerTones)

/**
 * 账本主色的 8 种选择。第一种是原来的深绿（#277263），深色值就是原来深色主题里的值。
 * 每种颜色浅色、深色都写明，主色上的字、主色与背景和卡片之间的对比度都至少 4.5:1。
 */
object LedgerPalette {
    val colors: List<LedgerColor> = listOf(
        color("green", 0xFF277263, 0xFFFFFFFF, 0xFFCDEDE3, 0xFF0B3B31, 0xFF86D4C0, 0xFF00382E, 0xFF1B5246, 0xFFCDEDE3),
        color("navy", 0xFF1D3557, 0xFFFFFFFF, 0xFFD6E2F3, 0xFF0E2140, 0xFFA9C4EC, 0xFF0F2747, 0xFF2A4468, 0xFFD6E2F3),
        color("brown", 0xFF9A5418, 0xFFFFFFFF, 0xFFF7E3CF, 0xFF3B1F05, 0xFFF2B98A, 0xFF4A2706, 0xFF6B3C12, 0xFFF7E3CF),
        color("purple", 0xFF6A4DB8, 0xFFFFFFFF, 0xFFE6DEFA, 0xFF25145A, 0xFFCBBBF5, 0xFF2F1B66, 0xFF4A3590, 0xFFE6DEFA),
        color("rose", 0xFFA83A50, 0xFFFFFFFF, 0xFFF9DCE2, 0xFF40101C, 0xFFF5AFBD, 0xFF5A1323, 0xFF7E2A3B, 0xFFF9DCE2),
        color("teal", 0xFF1F7A70, 0xFFFFFFFF, 0xFFCDEEEA, 0xFF05332E, 0xFF7FD5CA, 0xFF003732, 0xFF18564F, 0xFFCDEEEA),
        color("blue", 0xFF2F5FB8, 0xFFFFFFFF, 0xFFDAE4F8, 0xFF0B2552, 0xFFADC6F5, 0xFF0E2C5E, 0xFF2A4A85, 0xFFDAE4F8),
        color("orange", 0xFF9C5A00, 0xFFFFFFFF, 0xFFFDE3BF, 0xFF3A2000, 0xFFF6BC6C, 0xFF452800, 0xFF6A3F00, 0xFFFDE3BF),
    )

    private val byKeyMap = colors.associateBy { it.key }

    /** 按存下的 key 找颜色；认不出（旧数据、写错）就用第一种深绿。 */
    fun byKey(key: String): LedgerColor = byKeyMap[key] ?: colors.first()

    private fun color(
        key: String,
        lp: Long, lop: Long, lc: Long, loc: Long,
        dp: Long, dop: Long, dc: Long, doc: Long,
    ) = LedgerColor(key, LedgerTones(lp, lop, lc, loc), LedgerTones(dp, dop, dc, doc))
}
