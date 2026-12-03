package dev.toolbox.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toolbox.R

/**
 * Space Grotesk 可变字体（字重轴 300–700），只用于数字。许可证见仓库 `licenses/SpaceGrotesk-OFL.txt`。
 * 原型只用到 500 和 700 两档。
 */
val SpaceGrotesk = FontFamily(
    Font(
        R.font.space_grotesk,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        R.font.space_grotesk,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
)

/**
 * 文字样式。界面文字用系统字体；读数用 Space Grotesk 并开启等宽数字（`tnum`），数字跳动时宽度不变。
 * 字号按原型的 CSS px 一比一换成 sp。样式里不带颜色，颜色由组件或调用方决定。
 * 通过 [ToolboxTheme.typography] 取用。
 */
@Immutable
class ToolboxTypography internal constructor(
    // ---- 界面文字（系统字体） ----
    /** 34 / 800。首页「工具箱」、分类页标题。 */
    val displayTitle: TextStyle,
    /** 20 / 800。工具页顶栏标题。 */
    val pageTitle: TextStyle,
    /** 19 / 800。首页分类色块的名称。 */
    val tileTitle: TextStyle,
    /** 18 / 800。说明卡标题。 */
    val sheetTitle: TextStyle,
    /** 17 / 800。主操作按钮。 */
    val primaryButton: TextStyle,
    /** 16 / 800。白色大卡片标题（频谱、曝光换算）、分类页工具名、指南针方位名。 */
    val cardTitle: TextStyle,
    /** 15 / 800。次要操作按钮、分类页分栏标题（测量 / 发出）。 */
    val secondaryButton: TextStyle,
    /** 15 / 700。分段切换、数据源列表的名称。 */
    val segment: TextStyle,
    /** 14 / 400，行高 1.5。说明卡正文。 */
    val body: TextStyle,
    /** 14 / 700。主读数区里的物理参照（「≈ 室内灯光」）。 */
    val bodyStrong: TextStyle,
    /** 13 / 400，行高 1.5。白卡片里的说明文字（「数据源 …」）。 */
    val note: TextStyle,
    /** 13 / 700。小节标签（「常用 · 实时读数」）、分类页面包屑。 */
    val sectionLabel: TextStyle,
    /** 12 / 600。读数卡标签、单位、色块副标题。 */
    val label: TextStyle,
    /** 12 / 700。状态标签。 */
    val chip: TextStyle,
    /** 11 / 700。浅灰小标签（「需要麦克风权限」）。 */
    val tag: TextStyle,
    /** 24 / 800。主读数后面的单位（dB、lux）。 */
    val unitLarge: TextStyle,

    // ---- 读数（Space Grotesk，等宽数字） ----
    /** 120 / 700。压暗模式的读数。 */
    val readingDim: TextStyle,
    /** 104 / 700。主读数（测光表、声级计）。 */
    val readingHero: TextStyle,
    /** 76 / 700。表盘中心的读数（指南针）。 */
    val readingDial: TextStyle,
    /** 64 / 700。较小的主读数（数据源详情页）。 */
    val readingLarge: TextStyle,
    /** 30 / 700。读数卡（水平仪）、曝光换算的快门值。 */
    val readingCardLarge: TextStyle,
    /** 28 / 700。读数卡（指南针、天空图）、首页常用读数。 */
    val readingCard: TextStyle,
    /** 24 / 700。最小 / 平均 / 最大统计格。 */
    val readingStat: TextStyle,
    /** 18 / 700。数据源列表行的读数。 */
    val readingRow: TextStyle,
    /** 14 / 700。行内数字（「EV 7.0」）。 */
    val numericLabel: TextStyle,
    /** 12 / 500。卡片角落的数字说明（「峰值 1.2 kHz」）。 */
    val numericCaption: TextStyle,
    /** 11 / 500。坐标轴刻度（「20 Hz  200  2 k」）。 */
    val numericAxis: TextStyle,
)

/**
 * 原型里 `line-height: 1` 的大读数：行高等于字号，上下均分。
 * 注意：比字体自带行距（Space Grotesk 约 1.27 em）更小的行高，实测不生效（Compose 1.13，Android 16），
 * 真正收紧行高的是 [dev.toolbox.ui.components.NumericText]。读数请用 NumericText 显示，不要直接用 Text。
 */
private val TightLine = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
    mode = LineHeightStyle.Mode.Fixed,
)

private fun ui(size: Int, weight: FontWeight, lineHeight: TextUnit = TextUnit.Unspecified, letterSpacing: TextUnit = TextUnit.Unspecified) =
    TextStyle(
        fontFamily = FontFamily.Default,
        fontSize = size.sp,
        fontWeight = weight,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
    )

/**
 * 读数样式。字间距用 em 而不是 sp，这样读数被自动缩小时字间距跟着按比例缩。
 * [lineHeight] 是字号的倍数，对应 CSS 的 line-height。
 */
private fun numeric(size: Int, weight: FontWeight, lineHeight: Float? = null, letterSpacingPx: Float = 0f) =
    TextStyle(
        fontFamily = SpaceGrotesk,
        fontSize = size.sp,
        fontWeight = weight,
        fontFeatureSettings = "tnum",
        lineHeight = lineHeight?.em ?: TextUnit.Unspecified,
        lineHeightStyle = if (lineHeight != null) TightLine else null,
        letterSpacing = if (letterSpacingPx != 0f) (letterSpacingPx / size).em else TextUnit.Unspecified,
    )

internal val DefaultTypography = ToolboxTypography(
    displayTitle = ui(34, FontWeight.ExtraBold, lineHeight = 1.2.em, letterSpacing = (-0.5).sp),
    pageTitle = ui(20, FontWeight.ExtraBold),
    tileTitle = ui(19, FontWeight.ExtraBold),
    sheetTitle = ui(18, FontWeight.ExtraBold),
    primaryButton = ui(17, FontWeight.ExtraBold),
    cardTitle = ui(16, FontWeight.ExtraBold),
    secondaryButton = ui(15, FontWeight.ExtraBold),
    segment = ui(15, FontWeight.Bold),
    body = ui(14, FontWeight.Normal, lineHeight = 1.5.em),
    bodyStrong = ui(14, FontWeight.Bold),
    note = ui(13, FontWeight.Normal, lineHeight = 1.5.em),
    sectionLabel = ui(13, FontWeight.Bold),
    label = ui(12, FontWeight.SemiBold),
    chip = ui(12, FontWeight.Bold),
    tag = ui(11, FontWeight.Bold),
    unitLarge = ui(24, FontWeight.ExtraBold),

    readingDim = numeric(120, FontWeight.Bold, lineHeight = 1f, letterSpacingPx = -4f),
    readingHero = numeric(104, FontWeight.Bold, lineHeight = 1f, letterSpacingPx = -3f),
    readingDial = numeric(76, FontWeight.Bold, lineHeight = 1f, letterSpacingPx = -2f),
    readingLarge = numeric(64, FontWeight.Bold, lineHeight = 1f, letterSpacingPx = -1.5f),
    readingCardLarge = numeric(30, FontWeight.Bold, lineHeight = 1.1f),
    readingCard = numeric(28, FontWeight.Bold, lineHeight = 1.1f),
    readingStat = numeric(24, FontWeight.Bold),
    readingRow = numeric(18, FontWeight.Bold),
    numericLabel = numeric(14, FontWeight.Bold),
    numericCaption = numeric(12, FontWeight.Medium),
    numericAxis = numeric(11, FontWeight.Medium),
)
