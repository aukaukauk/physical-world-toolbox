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
)

/**
 * 一个分类的颜色：[container] 是色块本身，[onContainerSecondary] 是原型在这个色块上用的次要文字色（同色相的深色）。
 * 色块上的主文字和图形一律用 [ToolboxColors.ink]（对比度见各分类的注释）。
 * 在深色底上（说明卡）分类色直接当强调色用，七个分类色在 ink 上都 ≥ 7.6:1。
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
    /** 光与色。ink 12.3:1，次要文字 8.8:1。 */
    val light: CategoryColor,
    /** 声音。ink 7.7:1，次要文字 6.4:1。 */
    val sound: CategoryColor,
    /** 运动与振动。ink 8.5:1，次要文字 7.4:1。 */
    val motion: CategoryColor,
    /** 尺寸与角度。ink 11.2:1，次要文字 7.9:1。 */
    val size: CategoryColor,
    /** 位置与导航。ink 9.5:1，次要文字 7.3:1。 */
    val position: CategoryColor,
    /** 无线信号。ink 9.4:1，次要文字 7.7:1。 */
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
)

internal val DefaultCategoryColors = CategoryColors(
    light = CategoryColor(Color(0xFFFFD23F), Color(0xFF3D3206)),
    sound = CategoryColor(Color(0xFFFF8A65), Color(0xFF47190B)),
    motion = CategoryColor(Color(0xFFB9A7FF), Color(0xFF251A57)),
    size = CategoryColor(Color(0xFF7EE0B8), Color(0xFF0D3B28)),
    position = CategoryColor(Color(0xFF7CC4FF), Color(0xFF0B2F4D)),
    wireless = CategoryColor(Color(0xFFFF9ECF), Color(0xFF4D0F30)),
    device = CategoryColor(Color(0xFFCBD5E1), Color(0xFF1F2937)),
)
