package dev.toolbox.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * 圆角。层次只靠色块区分：不用阴影、渐变、描边。通过 [ToolboxTheme.shapes] 取用。
 */
@Immutable
class ToolboxShapes internal constructor(
    /** 正方形仪表区（水平仪、指南针、天空图）：44。 */
    val stage: Shape,
    /** 分类色的主读数区（测光表、声级计）、分类页头部：36。 */
    val panel: Shape,
    /** 说明卡：32。 */
    val sheet: Shape,
    /** 首页分类色块、白色大卡片（频谱、曝光换算）：28。 */
    val tile: Shape,
    /** 读数卡、小卡片、分类页工具卡：22。 */
    val card: Shape,
    /** 数据源列表行：18。 */
    val row: Shape,
    /** 按钮、分段、标签：全圆角。 */
    val pill: Shape,
    /** 主操作按钮在「进行中」状态（录制中、已锁定）变形后的圆角：20。 */
    val pillActive: Shape,
)

internal val DefaultShapes = ToolboxShapes(
    stage = RoundedCornerShape(44.dp),
    panel = RoundedCornerShape(36.dp),
    sheet = RoundedCornerShape(32.dp),
    tile = RoundedCornerShape(28.dp),
    card = RoundedCornerShape(22.dp),
    row = RoundedCornerShape(18.dp),
    pill = CircleShape,
    pillActive = RoundedCornerShape(20.dp),
)

/** 原型里反复出现的间距和尺寸，单位 dp。 */
object ToolboxDimens {
    /** 页面四周留白。 */
    val ScreenPadding = 20.dp

    /** 工具页里各块之间的间距。 */
    val SectionGap = 14.dp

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
