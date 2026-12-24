package app.tally.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.tally.core.ledger.LedgerColor
import app.tally.core.ledger.LedgerPalette

/** 固定配色，主色是图标的深绿 #277263，不跟系统壁纸取色。浅色：浅灰底、白色卡片。每个颜色都写明，不留默认的偏紫色。 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF277263),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEDE3),
    onPrimaryContainer = Color(0xFF0B3B31),
    inversePrimary = Color(0xFF86D4C0),
    secondary = Color(0xFF4A635B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCEEE7),
    onSecondaryContainer = Color(0xFF14352C),
    tertiary = Color(0xFF7A5A00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE7A8),
    onTertiaryContainer = Color(0xFF3D2D00),
    background = Color(0xFFF3F5F4),
    onBackground = Color(0xFF191D1B),
    surface = Color(0xFFF3F5F4),
    onSurface = Color(0xFF191D1B),
    surfaceVariant = Color(0xFFE6EAE8),
    onSurfaceVariant = Color(0xFF4A524F),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF2E3230),
    inverseOnSurface = Color(0xFFEFF2F0),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410000),
    outline = Color(0xFF727976),
    outlineVariant = Color(0xFFC2C9C5),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFD8DBD9),
    // 卡片、对话框、按键用的几档都是白色；surfaceContainer 是键盘底和菜单，稍灰一点好衬出白按键
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEBEEEC),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color.White,
)

private val DarkCard = Color(0xFF1D2321)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF86D4C0),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF1B5246),
    onPrimaryContainer = Color(0xFFCDEDE3),
    inversePrimary = Color(0xFF277263),
    secondary = Color(0xFFB1CCC2),
    onSecondary = Color(0xFF1D352D),
    secondaryContainer = Color(0xFF2A423A),
    onSecondaryContainer = Color(0xFFDCEEE7),
    tertiary = Color(0xFFF2C65A),
    onTertiary = Color(0xFF402D00),
    tertiaryContainer = Color(0xFF5C4300),
    onTertiaryContainer = Color(0xFFFFE7A8),
    background = Color(0xFF101413),
    onBackground = Color(0xFFE0E4E2),
    surface = Color(0xFF101413),
    onSurface = Color(0xFFE0E4E2),
    surfaceVariant = Color(0xFF2C3331),
    onSurfaceVariant = Color(0xFFBEC6C2),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFE0E4E2),
    inverseOnSurface = Color(0xFF2E3230),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690000),
    errorContainer = Color(0xFF930000),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF88918D),
    outlineVariant = Color(0xFF404845),
    surfaceBright = Color(0xFF363B39),
    surfaceDim = Color(0xFF101413),
    surfaceContainerLowest = DarkCard,
    surfaceContainerLow = DarkCard,
    surfaceContainer = Color(0xFF131716),
    surfaceContainerHigh = DarkCard,
    surfaceContainerHighest = DarkCard,
)

/** 卡片（medium）圆角大一点。 */
private val TallyShapes = Shapes(medium = RoundedCornerShape(16.dp))

/**
 * Material 3 主题：深浅色跟随系统。[accent] 是账本主色，只换主色那几项（主色、主色上的字、主色浅底和上面的字，
 * 以及反色主色）；其余底色、卡片、文字、错误色都不变。默认是第一种深绿，和原来的主题逐项一样。
 */
@Composable
fun TallyTheme(accent: LedgerColor = LedgerPalette.colors[0], content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val base = if (dark) DarkColors else LightColors
    val tones = if (dark) accent.dark else accent.light
    // 反色主色用另一种模式下的主色：深绿时正好是原来写死的值
    val inverse = if (dark) accent.light else accent.dark
    val scheme = base.copy(
        primary = Color(tones.primary),
        onPrimary = Color(tones.onPrimary),
        primaryContainer = Color(tones.primaryContainer),
        onPrimaryContainer = Color(tones.onPrimaryContainer),
        inversePrimary = Color(inverse.primary),
    )
    MaterialTheme(colorScheme = scheme, shapes = TallyShapes, content = content)
}

/** 金额数字用等宽数字（tnum），上下对齐。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

object AmountColors {
    /** 预算快用完时的橙色。 */
    val warning: Color
        @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFFFFB870) else Color(0xFFA65A00)

    /** 收入用绿色。 */
    val income: Color
        @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFF7FD6A8) else Color(0xFF2E7D5B)

    /** 支出用偏红的中性色，不刺眼。 */
    val expense: Color
        @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFFE8B4AE) else Color(0xFF8C3B33)
}
