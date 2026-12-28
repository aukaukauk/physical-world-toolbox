package dev.toolbox.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.dp

/**
 * 圆角。层次只靠色块区分：不用阴影、渐变、描边。通过 [ToolboxTheme.shapes] 取用。
 *
 * 全部是平滑（连续曲率）圆角 [SmoothCornerShape]，平滑度 [DefaultCornerSmoothing]。胶囊（[pill]）两端也是平滑端头，
 * 正方形元素用它时仍是正圆。
 */
@Immutable
class ToolboxShapes internal constructor(
    /** 正方形仪表区（水平仪、指南针、天空图）：44。 */
    val stage: SmoothCornerShape,
    /** 分类色的主读数区（照度计、声级计）、分类页头部：36。 */
    val panel: SmoothCornerShape,
    /** 说明卡：32。 */
    val sheet: SmoothCornerShape,
    /** 首页分类色块、白色大卡片（频谱、曝光换算）：28。 */
    val tile: SmoothCornerShape,
    /** 读数卡、小卡片、分类页工具卡：22。 */
    val card: SmoothCornerShape,
    /** 数据源列表行：18。 */
    val row: SmoothCornerShape,
    /**
     * 按钮、分段、标签、导航栏：全圆角的平滑胶囊（[SmoothCapsuleShape]），直边逐渐弯进两端，不是直接接半圆。
     * 正方形元素（圆形图标按钮、圆点）用它也是正圆，和 `CircleShape` 一样。
     */
    val pill: SmoothCornerShape,
    /** 主操作按钮在「进行中」状态（录制中、已锁定）变形后的圆角：20。 */
    val pillActive: SmoothCornerShape,
    /** 数据源详情页的白色主读数区：32（和说明卡同值，名字按用途分开）。 */
    val dataPanel: SmoothCornerShape,
    /** 相机取景框：26，放在分类色主读数区里面，比外框（36）小一圈。 */
    val viewfinder: SmoothCornerShape,
    /** 色块：预设颜色、记录行左边的分类色方块，14。 */
    val swatch: SmoothCornerShape,
)

internal val DefaultShapes = ToolboxShapes(
    stage = SmoothCornerShape(44.dp),
    panel = SmoothCornerShape(36.dp),
    sheet = SmoothCornerShape(32.dp),
    tile = SmoothCornerShape(28.dp),
    card = SmoothCornerShape(22.dp),
    row = SmoothCornerShape(18.dp),
    pill = SmoothCapsuleShape,
    pillActive = SmoothCornerShape(20.dp),
    dataPanel = SmoothCornerShape(32.dp),
    viewfinder = SmoothCornerShape(26.dp),
    swatch = SmoothCornerShape(14.dp),
)

/** 原型里反复出现的间距和尺寸，单位 dp。 */
object ToolboxDimens {
    /** 页面四周留白。 */
    val ScreenPadding = 20.dp

    /** 工具页里各块之间的间距（v0.0.1 的五个工具页）。 */
    val SectionGap = 14.dp

    /** v2 新页面（分类页、数据源详情页、新工具页）各块之间的间距。传给 [dev.toolbox.ui.components.ToolScaffold] 的 sectionGap。 */
    val SectionGapCompact = 12.dp

    /** 分类页工具卡、数据源药丸之间的间距。 */
    val TileGap = 8.dp

    /** 底部导航栏的高度（不含手势条）。 */
    val BottomNavHeight = 68.dp

    /**
     * 有底部导航栏的页面，可滚动内容底部要留出的高度：导航栏 68 + 离屏幕底边 20。
     * 手势条的高度另算（页面已经按 safe drawing 避让了）。
     */
    val BottomNavClearance = 88.dp

    /** 首页各块之间的间距。 */
    val HomeSectionGap = 18.dp

    /** 三格读数、两列色块之间的间距。 */
    val GridGap = 10.dp

    /** 分类色主读数区的内边距。 */
    val PanelPadding = 22.dp

    /** 可点击区域的最小边长。 */
    val MinTouchTarget = 48.dp

    /** 主 / 次操作按钮的高度。 */
    val ActionButtonHeight = 60.dp
}
