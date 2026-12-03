package dev.toolbox.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/*
 * 色值来自 PRD「设计语言 · 颜色」和网页原型。只有浅色主题，不用 dynamic color：
 * 颜色在这里表示分类和状态，不能跟着壁纸变。
 *
 * 所有文字 / 底色组合都按 WCAG 算过对比度（正文要求 ≥ 4.5:1），结果写在每个颜色的注释里。
 */

/** 固定的界面颜色。通过 [ToolboxTheme.colors] 取用。 */
@Immutable
class ToolboxColors internal constructor(
    /** 页面底色。 */
    val background: Color,
    /** 白色卡片、圆形按钮、次要操作按钮。 */
    val card: Color,
    /** 文字和图形统一用的深色；深色卡片、主操作按钮、选中的分段也用它做底。在 background 上 16.2:1，在白上 17.8:1。 */
    val ink: Color,
    /** 次要文字。白上 7.7:1，background 上 7.0:1，track 上 6.1:1。 */
    val inkSecondary: Color,
    /** 深色底上的主文字（白）。 */
    val onInk: Color,
    /** 深色底上的次要文字，例如深色读数卡的标签。ink 上 11.4:1。 */
    val onInkSecondary: Color,
    /** 分段切换的底槽、浅灰标签的底色。 */
    val track: Color,
    /** 警示和录制中，只用于这两种状态，不和分类色混用。白字在上 5.2:1。 */
    val alert: Color,
    /** 警示红上的文字（白）。 */
    val onAlert: Color,
    /** 分类色上的未点亮刻度，例如电平条没亮的段（ink 16%）。只用于图形，不用于文字。 */
    val meterOff: Color,
    /** 仪表里的参考线：参考环、十字线（ink 22%）。只用于图形。 */
    val guide: Color,
    /** 刻度条的底轨（ink 18%）。只用于图形。 */
    val scaleTrack: Color,
    /** 白卡片上的未激活柱子，例如没参与定位的卫星。只用于图形。 */
    val barInactive: Color,
    /** 测光表「压暗屏幕测量」的纯黑底。 */
    val dimBackground: Color,
    /** 压暗模式下的暗金色读数。黑底上 8.7:1。 */
    val dimReading: Color,
    /** 压暗模式下的提示文字。黑底上 6.5:1。 */
    val dimHint: Color,
    /** 多轴曲线的 X 分量（橙红实线）。白上 5.2:1。只画线和图例色条。 */
    val seriesX: Color,
    /** 多轴曲线的 Y 分量（蓝色实线）。白上 4.9:1。 */
    val seriesY: Color,
    /** 多轴曲线的 Z 分量（灰色点线，靠线型和 X / Y 区分，不只靠颜色）。白上 4.8:1。 */
    val seriesZ: Color,
    /** 参照刻度条上「正常范围」那一段，叠在 track 上。只用于图形（和 track 1.6:1，旁边有数字标注）。 */
    val referenceBand: Color,
    /** 相机取景框没有画面时的深灰底。 */
    val viewfinder: Color,
    /** 取景框上的小字（「相机画面」）。viewfinder 上 4.6:1。 */
    val onViewfinder: Color,
    /** 深色卡片上的进度条底轨（track 的深色版本）。只用于图形。 */
    val trackOnInk: Color,
)

/**
 * 一个分类的颜色：[container] 是色块本身，[onContainerSecondary] 是原型在这个色块上用的次要文字色（同色相的深色）。
 * 色块上的主文字和图形一律用 [ToolboxColors.ink]（对比度见各分类的注释）。
 * 在深色底上（说明卡、分类页带实时读数的深色工具卡）分类色直接当强调色用，七个分类色在 ink 上都 ≥ 7.7:1。
 * 分类色上不要放白字（最高只有 2.3:1）。
 */
@Immutable
data class CategoryColor(
    val container: Color,
    val onContainerSecondary: Color,
) {
    /** 色块上的主文字和图形颜色，七个分类都是 ink。 */
    val content: Color get() = Ink
}

/**
 * 七个分类色，名称和工具层的七个分类一一对应。故意不依赖 `core/` 里的枚举，
 * 由调用方自己把分类映射到这里的属性。
 */
@Immutable
class CategoryColors internal constructor(
    /** 光与色。ink 12.4:1，次要文字 8.8:1。 */
    val light: CategoryColor,
    /** 声音。ink 7.8:1，次要文字 6.5:1。 */
    val sound: CategoryColor,
    /** 运动与振动。ink 8.6:1，次要文字 7.4:1。 */
    val motion: CategoryColor,
    /** 尺寸与角度。ink 11.2:1，次要文字 7.9:1。 */
    val size: CategoryColor,
    /** 位置与导航。ink 9.5:1，次要文字 7.3:1。 */
    val position: CategoryColor,
    /** 无线信号。ink 9.5:1，次要文字 7.8:1。 */
    val wireless: CategoryColor,
    /** 设备本体。ink 12.0:1，次要文字 9.9:1。 */
    val device: CategoryColor,
) {
    /** 按首页排列顺序列出全部七个分类色。 */
    val all: List<CategoryColor> get() = listOf(light, sound, motion, size, position, wireless, device)
}

internal val Ink = Color(0xFF14181F)

internal val DefaultColors = ToolboxColors(
    background = Color(0xFFF2F4F7),
    card = Color(0xFFFFFFFF),
    ink = Ink,
    inkSecondary = Color(0xFF4A5464),
    onInk = Color(0xFFFFFFFF),
    onInkSecondary = Color(0xFFC8D0DA),
    track = Color(0xFFE1E6EC),
    alert = Color(0xFFCE2C31),
    onAlert = Color(0xFFFFFFFF),
    meterOff = Ink.copy(alpha = 0.16f),
    guide = Ink.copy(alpha = 0.22f),
    scaleTrack = Ink.copy(alpha = 0.18f),
    barInactive = Color(0xFFB8C2CE),
    dimBackground = Color(0xFF000000),
    dimReading = Color(0xFFC9A227),
    dimHint = Color(0xFF8A8F98),
    seriesX = Color(0xFFC2410C),
    seriesY = Color(0xFF1D6FD6),
    seriesZ = Color(0xFF6B7280),
    referenceBand = Color(0xFFAEB9C6),
    viewfinder = Color(0xFF262B33),
    onViewfinder = Color(0xFF8A93A0),
    trackOnInk = Color(0xFF3A424E),
)

/*
 * v2 设计稿把七个分类色的彩度降了一档（约 80%），明度不变；同色相的次要文字色没有变。
 * 旧值：光与色 #FFD23F、声音 #FF8A65、运动 #B9A7FF、尺寸 #7EE0B8、位置 #7CC4FF、无线 #FF9ECF、设备 #CBD5E1。
 */
internal val DefaultCategoryColors = CategoryColors(
    light = CategoryColor(Color(0xFFF7D46C), Color(0xFF3D3206)),
    sound = CategoryColor(Color(0xFFF19376), Color(0xFF47190B)),
    motion = CategoryColor(Color(0xFFB8ABF1), Color(0xFF251A57)),
    size = CategoryColor(Color(0xFF91DCBB), Color(0xFF0D3B28)),
    position = CategoryColor(Color(0xFF8BC3F2), Color(0xFF0B2F4D)),
    wireless = CategoryColor(Color(0xFFF4A6CC), Color(0xFF4D0F30)),
    device = CategoryColor(Color(0xFFCDD5DE), Color(0xFF1F2937)),
)
