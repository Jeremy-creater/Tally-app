package app.tally.ui.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

private val SmallestName = 9.sp

/**
 * 图标下面的分类名：固定一行。放得下用 [style] 的字号，放不下按 0.5sp 一档缩小，最小 9sp，再长用省略号。
 * 高度至少是原字号的一行：中文字实际比样式写的行高高一点，不垫高的话缩小的名字会让按钮变矮。
 */
@Composable
fun CategoryName(
    name: String,
    style: TextStyle,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
) {
    val measurer = rememberTextMeasurer()
    val fullLine = with(LocalDensity.current) {
        measurer.measure("国", style.copy(fontWeight = fontWeight ?: style.fontWeight), maxLines = 1).size.height.toDp()
    }
    Text(
        name,
        Modifier.heightIn(min = fullLine),
        style = style,
        color = color,
        fontWeight = fontWeight,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(SmallestName, style.fontSize, 0.5.sp),
    )
}
