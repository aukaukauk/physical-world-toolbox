package dev.toolbox.ui.components

import androidx.annotation.StringRes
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxTheme

/** 说明卡里带小标题的一段。 */
@Immutable
data class InfoSection(val label: String, val text: String)

/**
 * 一个工具的说明，写成资源编号：交给 [ToolScaffold] 就有右上角的按钮和 [InfoSheet]，页面不用自己记开没开。
 *
 * @property category 用所属分类的颜色。
 * @property title 工具的名称；为 null 时用页面标题，标题会变的页面（进到第二层、标题是设备名）要写明。
 */
@Immutable
data class ToolInfo(
    val category: Category,
    @StringRes val what: Int,
    @StringRes val principle: Int?,
    @StringRes val usage: Int,
    @StringRes val title: Int? = null,
    val more: List<InfoSection> = emptyList(),
)

/** 画 [info] 写的说明卡，[title] 是它没写名称时用的。 */
@Composable
fun InfoSheet(info: ToolInfo, visible: Boolean, onDismiss: () -> Unit, title: String) = InfoSheet(
    visible = visible,
    onDismiss = onDismiss,
    accentColor = info.category.color.container,
    title = info.title?.let { stringResource(it) } ?: title,
    what = stringResource(info.what),
    principle = info.principle?.let { stringResource(it) },
    usage = stringResource(info.usage),
    more = info.more,
)

/**
 * 说明卡：从底部升起的深色卡片，只讲三件事，加起来一百来字：
 * 1. [what] 这个工具是什么，一两句，不写小标题，直接接在标题下面；
 * 2. [principle] 用了什么、大致怎么实现的。会让人误信读数的误差也在这里带一句；
 * 3. [usage] 怎么用。会让人用不成的条件（权限、系统版本、环境）也写在这里。
 *
 * 量程、分辨率、算法参数不进说明卡。只有别处查不到的操作（触摸板手势之类）才另加一段 [more]。
 *
 * @param title 工具的名称，和页面标题一致。
 * @param principle 没有原理可讲的工具（大字板）传 null，不写这一段。
 */
@Composable
fun InfoSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    what: String,
    principle: String?,
    usage: String,
    modifier: Modifier = Modifier,
    more: List<InfoSection> = emptyList(),
) {
    ToolSheet(visible, onDismiss, accentColor, title, stringResource(R.string.ui_info_close), modifier) {
        val body = ToolboxTheme.typography.body
        val ink = ToolboxTheme.colors.onInk
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(text = what, style = body, color = ink)
            if (principle != null) InfoSectionText(accentColor, stringResource(R.string.ui_info_principle), principle)
            InfoSectionText(accentColor, stringResource(R.string.ui_info_usage), usage)
            more.forEach { InfoSectionText(accentColor, it.label, it.text) }
        }
    }
}

@Composable
private fun InfoSectionText(accentColor: Color, label: String, text: String) {
    val typography = ToolboxTheme.typography
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = label, style = typography.body.copy(fontWeight = typography.sheetTitle.fontWeight), color = accentColor)
        Text(text = text, style = typography.body, color = ToolboxTheme.colors.onInk)
    }
}

/** 参数卡的一行：左边是项目名，右边是内容。 */
@Immutable
data class FactRow(val label: String, val text: String)

/**
 * 参数卡：外框和 [InfoSheet] 一样，里面是一行一项的参数（型号、厂商、量程……），用在数据源的详情页。
 * 项目名用所属分类色 [accentColor]（七个分类色在 inkFill 底上对比度都 ≥ 4.5:1）。
 */
@Composable
fun FactSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    rows: List<FactRow>,
    modifier: Modifier = Modifier,
) {
    ToolSheet(visible, onDismiss, accentColor, title, stringResource(R.string.ui_info_close), modifier) {
        FactRows(accentColor, rows)
    }
}

@Composable
private fun FactRows(accentColor: Color, rows: List<FactRow>) {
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

@Preview(name = "说明卡", widthDp = 390, heightDp = 812, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "说明卡 · 窄屏大字", widthDp = 360, heightDp = 800, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun InfoSheetPreview() {
    ToolboxTheme(reducedMotion = true) {
        InfoSheet(
            visible = true,
            onDismiss = {},
            accentColor = ToolboxTheme.categories.sound.container,
            title = stringResource(R.string.tool_sound_level),
            what = stringResource(R.string.sound_info_what),
            principle = stringResource(R.string.sound_info_principle),
            usage = stringResource(R.string.sound_info_usage),
        )
    }
}

@Preview(name = "参数卡", widthDp = 390, heightDp = 600, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun FactSheetPreview() {
    ToolboxTheme(reducedMotion = true) {
        FactSheet(
            visible = true,
            onDismiss = {},
            accentColor = ToolboxTheme.categories.motion.container,
            title = "加速度计",
            rows = listOf(
                FactRow("型号", "LSM6DSO"),
                FactRow("量程", "78.4 m/s²"),
                FactRow("上报方式", "连续上报"),
            ),
        )
    }
}
