package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.ui.theme.ToolboxTheme

/** 说明卡的一行：左边是项目名，右边是内容。 */
@Immutable
data class InfoSheetRow(val label: String, val text: String)

/**
 * 说明卡：从底部升起的深色卡片，离屏幕边缘 12 dp，圆角 32。
 * 一般四行，小标题由调用方给（[InfoSheetRow.label]），所以测量类和发出类都能用：
 * - 测量类：能测什么 / 范围 / 误差 / 何时失灵；
 * - 发出类（v2 稿的颜色发生器、频闪灯）：能做什么 / 范围 / 注意 / 何时失灵。
 * 这六个小标题在 `strings_ui.xml` 里有现成的（`ui_info_*`），新页面直接用；行数也不限于四行。
 * 项目名和关闭按钮用所属分类色 [accentColor]（七个分类色在 inkFill 底上对比度都 ≥ 4.5:1）。
 *
 * 升起、拖动、关闭和滚动都由 [ToolSheet] 处理。
 */
@Composable
fun InfoSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    closeContentDescription: String,
    rows: List<InfoSheetRow>,
    modifier: Modifier = Modifier,
) {
    ToolSheet(visible, onDismiss, accentColor, title, closeContentDescription, modifier) {
        InfoSheetRows(accentColor, rows)
    }
}

@Composable
private fun InfoSheetRows(accentColor: Color, rows: List<InfoSheetRow>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    BoxWithConstraints {
        val labelStyle = typography.body.copy(fontWeight = typography.sheetTitle.fontWeight)
        // 项目名一栏：原型 76 px，按 sp 换算跟着字号变宽；按实际最长的项目名再放宽，保证不折行。
        // 这一栏要超过 30% 才放得下时（窄屏 + 大字体），改成项目名在上、内容在下，内容才有足够的宽度。
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        // 量一次记下来，重组时不再重量（项目名、字号、密度变了才重量）
        val widest = remember(rows, labelStyle, measurer) {
            rows.maxOfOrNull { measurer.measure(it.label, labelStyle, maxLines = 1).size.width } ?: 0
        }
        val labelWidth = with(density) { maxOf(76.sp.toDp(), widest.toDp()) }
        val stacked = labelWidth > maxWidth * 0.3f
        Column(verticalArrangement = Arrangement.spacedBy(if (stacked) 14.dp else 10.dp)) {
            rows.forEach { row ->
                val label = @Composable {
                    Text(text = row.label, style = labelStyle, color = accentColor, maxLines = 1, softWrap = false)
                }
                if (stacked) {
                    Column(
                        modifier = Modifier.semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        label()
                        Text(text = row.text, style = typography.body, color = colors.onInk)
                    }
                } else {
                    Row(Modifier.semantics(mergeDescendants = true) { }) {
                        Box(Modifier.width(labelWidth)) { label() }
                        Text(
                            text = row.text,
                            style = typography.body,
                            color = colors.onInk,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "说明卡", widthDp = 390, heightDp = 600, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "说明卡 · 窄屏大字", widthDp = 360, heightDp = 800, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun InfoSheetPreview() {
    ToolboxTheme(reducedMotion = true) {
        InfoSheet(
            visible = true,
            onDismiss = {},
            accentColor = ToolboxTheme.categories.sound.container,
            title = "说明卡",
            closeContentDescription = "关闭说明卡",
            rows = listOf(
                InfoSheetRow("能测什么", "麦克风收到的声音强度，以及各频段的分布。"),
                InfoSheetRow("范围", "约 30–90 dB，频率 20 Hz–24 kHz（48 kHz 采样）。"),
                InfoSheetRow("误差", "未校准时只是相对值，不同手机之间不能比较。"),
                InfoSheetRow("何时失灵", "声音太大时麦克风会削波；手指挡住麦克风孔；系统降噪开启时。"),
            ),
        )
    }
}
