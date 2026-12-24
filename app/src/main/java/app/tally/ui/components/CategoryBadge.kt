package app.tally.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tally.core.category.CategoryBadges

/**
 * 一级分类的颜色，顺序对应 [CategoryBadges.colorIndex]：前 11 个依次是默认的支出一级分类。
 * 环形图用深色，圆标用同一色系的浅底（深色模式用暗底）。
 */
private val StrongColors: List<Color> = listOf(
    Color(0xFFD9722B), Color(0xFF3F74C9), Color(0xFF22897C), Color(0xFFCF4E73), Color(0xFF7359C0), Color(0xFFC8443B),
    Color(0xFF4353A3), Color(0xFFA7469E), Color(0xFFB07A0C), Color(0xFF477F35), Color(0xFF7E685C),
).also { require(it.size == CategoryBadges.COLOR_COUNT) }

private val LightTints: List<Color> = listOf(
    Color(0xFFFDEEDD), Color(0xFFE3ECFB), Color(0xFFDEF2EF), Color(0xFFFCE4EC), Color(0xFFEDE7F9), Color(0xFFFBE4E2),
    Color(0xFFE6E9F7), Color(0xFFF6E4F4), Color(0xFFFBEFD3), Color(0xFFE6F1E0), Color(0xFFEFE9E5),
).also { require(it.size == CategoryBadges.COLOR_COUNT) }

private val DarkTints: List<Color> = listOf(
    Color(0xFF4A3220), Color(0xFF23334F), Color(0xFF1B3F3A), Color(0xFF4A2633), Color(0xFF352C52), Color(0xFF4A2523),
    Color(0xFF282F4E), Color(0xFF432645), Color(0xFF453614), Color(0xFF28391F), Color(0xFF3B332E),
).also { require(it.size == CategoryBadges.COLOR_COUNT) }

/** 报表环形图用的颜色，和圆标同一色系。 */
fun categoryColor(colorIndex: Int): Color = StrongColors[colorIndex]

/**
 * 分类的圆形标记：浅色圆底上一个表情图标。纯装饰：读屏不读它（旁边就是分类名），只留一个测试标记。
 */
@Composable
fun CategoryBadge(icon: String, colorIndex: Int, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    // 字号按圆的大小定，不随系统字体放大，免得撑出圆外
    val fontSize = with(LocalDensity.current) { (size * 0.5f).toSp() }
    val tint = if (isSystemInDarkTheme()) DarkTints[colorIndex] else LightTints[colorIndex]
    val measurer = rememberTextMeasurer()
    // 文字颜色只对不是彩色表情的字起作用（如 ☔ 在有些手机上是单色的）
    val color = MaterialTheme.colorScheme.onSurface
    // 图标直接画上去，不放文字控件：语义树里没有它
    Spacer(
        modifier.size(size).background(tint, CircleShape)
            .drawBehind {
                val text = measurer.measure(icon, TextStyle(color = color, fontSize = fontSize), softWrap = false, maxLines = 1)
                drawText(text, topLeft = Offset((this.size.width - text.size.width) / 2f, (this.size.height - text.size.height) / 2f))
            }
            .clearAndSetSemantics { testTag = "badge:$icon:$colorIndex" },
    )
}
