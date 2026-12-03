package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 工具页顶栏：左边返回，中间标题，右边说明卡按钮「i」。
 * 没有说明卡（[onInfo] 为 null）时右边留出同样宽的空位，标题保持居中。
 * 标题太长（大字体）时换行，最多两行。
 *
 * @param titleStyle 默认 20 sp 粗体；分类页的面包屑「工具 / 声音」用 sectionLabel 配次要文字色。
 */
@Composable
fun ToolTopBar(
    title: String,
    onBack: () -> Unit,
    backContentDescription: String,
    modifier: Modifier = Modifier,
    onInfo: (() -> Unit)? = null,
    infoContentDescription: String? = null,
    titleStyle: TextStyle = ToolboxTheme.typography.pageTitle,
    titleColor: androidx.compose.ui.graphics.Color = ToolboxTheme.colors.ink,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackButton(onClick = onBack, contentDescription = backContentDescription)
        Text(
            text = title,
            style = titleStyle,
            color = titleColor,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .semantics { heading() },
        )
        if (onInfo != null) {
            InfoButton(onClick = onInfo, contentDescription = infoContentDescription.orEmpty())
        } else {
            Spacer(Modifier.size(ToolboxDimens.MinTouchTarget))
        }
    }
}

/**
 * 工具页骨架（PRD「页面结构 · 工具页」）：
 *
 * - 整页浅灰底，内容避开状态栏、导航栏、刘海（safe drawing），四周留白 20。
 * - 顶栏 [ToolTopBar]。
 * - 中间是内容列，块与块之间 14，内容超出时可以滚动（窄屏、大字体）。
 * - 底部固定一行操作 [bottomBar]，通常是 [ToolActionRow]；不随内容滚动。
 * - [overlay] 画在最上层、铺满整屏（不受留白和系统栏约束），用来放 [InfoSheet] 这类浮层。
 * - [sectionGap]：块间距。v0.0.1 的五个工具页是 14；v2 稿的新工具页、分类页、数据源页是 12，
 *   传 [ToolboxDimens.SectionGapCompact]。
 *
 * 例：
 * ```
 * ToolScaffold(
 *     title = stringResource(R.string.tool_level),
 *     onBack = onBack, backContentDescription = …,
 *     onInfo = { showInfo = true }, infoContentDescription = …,
 *     bottomBar = { ToolActionRow(primary = { … }, secondary = { … }) },
 *     overlay = { InfoSheet(visible = showInfo, onDismiss = { showInfo = false }, …) },
 * ) {
 *     InstrumentStage(…) { … }
 *     ReadingCardRow { … }
 * }
 * ```
 */
@Composable
fun ToolScaffold(
    title: String,
    onBack: () -> Unit,
    backContentDescription: String,
    modifier: Modifier = Modifier,
    onInfo: (() -> Unit)? = null,
    infoContentDescription: String? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
    sectionGap: Dp = ToolboxDimens.SectionGap,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(ToolboxDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(sectionGap),
        ) {
            ToolTopBar(
                title = title,
                onBack = onBack,
                backContentDescription = backContentDescription,
                onInfo = onInfo,
                infoContentDescription = infoContentDescription,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(sectionGap),
                content = content,
            )
            if (bottomBar != null) bottomBar()
        }
        overlay()
    }
}

@Preview(name = "工具页骨架", widthDp = 390, heightDp = 844)
@Composable
private fun ToolScaffoldPreview() {
    ToolboxTheme(reducedMotion = true) {
        var info by remember { mutableStateOf(false) }
        val size = ToolboxTheme.categories.size
        ToolScaffold(
            title = "水平仪",
            onBack = {},
            backContentDescription = "返回",
            onInfo = { info = true },
            infoContentDescription = "查看说明卡",
            bottomBar = {
                ToolActionRow(
                    primary = { PrimaryActionButton("锁定读数", {}) },
                    secondary = { SecondaryActionButton("置零", {}) },
                )
            },
            overlay = {
                InfoSheet(
                    visible = info,
                    onDismiss = { info = false },
                    accentColor = size.container,
                    title = "说明卡",
                    closeContentDescription = "关闭说明卡",
                    rows = listOf(InfoSheetRow("能测什么", "手机平放时，表面相对水平面的倾斜角度。")),
                )
            },
        ) {
            InstrumentStage(size.container) {
                StatusChip("未水平", Modifier.align(Alignment.TopStart).padding(18.dp))
            }
            ReadingCardRow {
                ReadingCard("倾角", "1.2°", dark = true, size = ReadingCardSize.Large)
                ReadingCard("左右 X", "+0.8°", size = ReadingCardSize.Large)
                ReadingCard("前后 Y", "−0.9°", size = ReadingCardSize.Large)
            }
        }
    }
}
