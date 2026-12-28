package dev.toolbox.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/*
 * 颜色的角色来自 PRD「设计语言 · 颜色」和网页原型；色值在 v3 整体调柔过（见文件末尾的说明）。
 * 只有浅色主题，不用 dynamic color：颜色在这里表示分类和状态，不能跟着壁纸变。
 *
 * 所有文字 / 底色组合都按 WCAG 算过对比度（正文要求 ≥ 4.5:1），结果写在每个颜色的注释里。
 */

/** 固定的界面颜色。通过 [ToolboxTheme.colors] 取用。 */
@Immutable
class ToolboxColors internal constructor(
    /** 页面底色。 */
    val background: Color,
    /** 浅色卡片（暖白）、圆形按钮、次要操作按钮。 */
    val card: Color,
    /** 文字和图形统一用的深色（深靛蓝，不是黑）。在 background 上 11.9:1，在 card 上 13.0:1。大面积的深色块不用它，用 [inkFill]。 */
    val ink: Color,
    /**
     * 深色块的底色：主操作按钮、选中的分段和导航项、深色卡片、说明卡、深色标签。比 [ink] 浅一档的灰蓝，
     * 铺成大块时不发闷。上面的文字用 [onInk]（7.8:1）和 [onInkSecondary]，七个分类色在它上面当强调色都 ≥ 4.5:1。
     * 不要用来写字、画细线：那是 [ink] 的事。
     */
    val inkFill: Color,
    /** 次要文字。card 上 6.7:1，background 上 6.1:1，track 上 5.3:1。 */
    val inkSecondary: Color,
    /** 深色块（[inkFill]）上的主文字（白）。 */
    val onInk: Color,
    /** 深色块上的次要文字，例如说明卡和校准卡里的说明。inkFill 上 5.8:1。 */
    val onInkSecondary: Color,
    /** 分段切换的底槽、浅灰标签的底色。 */
    val track: Color,
    /** 警示和录制中，只用于这两种状态，不和分类色混用。白字在上 5.1:1。 */
    val alert: Color,
    /** 警示红上的文字（白）。 */
    val onAlert: Color,
    /** 分类色上的未点亮刻度，例如电平条没亮的段（ink 16%）。只用于图形，不用于文字。 */
    val meterOff: Color,
    /** 仪表里的参考线：参考环、十字线（ink 22%）。只用于图形。 */
    val guide: Color,
    /** 刻度条的底轨（ink 18%）。只用于图形。 */
    val scaleTrack: Color,
    /** 卡片上的未激活柱子，例如没参与定位的卫星。只用于图形。 */
    val barInactive: Color,
    /** 照度计「压暗屏幕」的纯黑底。 */
    val dimBackground: Color,
    /** 压暗模式下的暗金色读数。黑底上 8.7:1。 */
    val dimReading: Color,
    /** 压暗模式下的提示文字。黑底上 6.5:1。 */
    val dimHint: Color,
    /** 多轴曲线的 X 分量（橙红实线）。card 上 5.1:1。只画线和图例色条。 */
    val seriesX: Color,
    /** 多轴曲线的 Y 分量（蓝色实线）。card 上 4.8:1。 */
    val seriesY: Color,
    /**
     * 多轴曲线的 Z 分量（绿色实线）。card 上 4.9:1。不借用惯性那一对绿：色块太浅（card 上 1.6:1），
     * 色块上的深色文字色又太暗，细线看上去和 ink 的合成值粗线分不开。
     */
    val seriesZ: Color,
    /** 参照刻度条上「正常范围」那一段，叠在 track 上。只用于图形（和 track 1.6:1，旁边有数字标注）。 */
    val referenceBand: Color,
    /** 相机取景框没有画面时的深色底。 */
    val viewfinder: Color,
    /** 取景框上的小字（「已锁定」「预览已关闭」）。viewfinder 上 5.3:1。 */
    val onViewfinder: Color,
    /** 深色块（[inkFill]）上的进度条底轨（track 的深色版本）。只用于图形。 */
    val trackOnInk: Color,
    /** 关着的开关的底色。只用于图形；开没开还能从圆钮的位置看出来。 */
    val switchOff: Color,
)

/**
 * 一个分类的颜色：[container] 是色块本身，[onContainerSecondary] 是原型在这个色块上用的次要文字色（同色相的深色）。
 * 色块上的主文字和图形一律用 [ToolboxColors.ink]（对比度见各分类的注释）。
 * 在深色块上（说明卡、分类页带实时读数的深色工具卡）分类色直接当强调色用，七个分类色在 inkFill 上是 4.6–5.3:1。
 * 分类色上不要放白字（最高只有 1.7:1）。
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
    /** 光学。ink 9.0:1，次要文字 8.6:1。 */
    val light: CategoryColor,
    /** 声学。ink 7.8:1，次要文字 8.8:1。 */
    val sound: CategoryColor,
    /** 惯性，绿。ink 8.2:1，次要文字 7.8:1。 */
    val motion: CategoryColor,
    /** 定位。ink 8.1:1，次要文字 8.3:1。 */
    val position: CategoryColor,
    /** 射频。ink 7.8:1，次要文字 8.7:1。 */
    val wireless: CategoryColor,
    /** 综合，紫。ink 7.9:1，次要文字 9.1:1。 */
    val other: CategoryColor,
    /** 设备本体。ink 8.0:1，次要文字 8.9:1。 */
    val device: CategoryColor,
) {
    /** 按首页排列顺序列出全部七个分类色。 */
    val all: List<CategoryColor> get() = listOf(light, sound, motion, position, wireless, other, device)
}

internal val Ink = Color(0xFF2A2E47)

internal val DefaultColors = ToolboxColors(
    background = Color(0xFFF4F2EE),
    card = Color(0xFFFEFCF9),
    ink = Ink,
    inkFill = Color(0xFF41517C),
    inkSecondary = Color(0xFF57596F),
    onInk = Color(0xFFFFFFFF),
    onInkSecondary = Color(0xFFDBDDEB),
    track = Color(0xFFE5E3DD),
    alert = Color(0xFFC43F3E),
    onAlert = Color(0xFFFFFFFF),
    meterOff = Ink.copy(alpha = 0.16f),
    guide = Ink.copy(alpha = 0.22f),
    scaleTrack = Ink.copy(alpha = 0.18f),
    barInactive = Color(0xFFC1BDB5),
    dimBackground = Color(0xFF000000),
    dimReading = Color(0xFFC9A227),
    dimHint = Color(0xFF8A8F98),
    seriesX = Color(0xFFC2410C),
    seriesY = Color(0xFF1D6FD6),
    seriesZ = Color(0xFF15803D),
    referenceBand = Color(0xFFB8B4AA),
    viewfinder = Color(0xFF35394D),
    onViewfinder = Color(0xFFAEB0BE),
    trackOnInk = Color(0xFF68769B),
    switchOff = Color(0xFFE5E3DD),
)

/**
 * 高对比度的那一套，设置里打开后用。色相不变，只拉开明暗：次要文字到 7:1 以上，刻度、参考线、关着的开关到 3:1 以上。
 * 主文字本来就有 12:1，分类色块和它上面的文字也都在 7:1 以上，不动。
 */
internal val HighContrastColors = ToolboxColors(
    background = DefaultColors.background,
    card = DefaultColors.card,
    ink = Ink,
    inkFill = Color(0xFF2F3D66),
    inkSecondary = Color(0xFF35374C),
    onInk = Color(0xFFFFFFFF),
    onInkSecondary = Color(0xFFF3F4FA),
    track = Color(0xFFD6D3CB),
    alert = Color(0xFFA32A2A),
    onAlert = Color(0xFFFFFFFF),
    // 没亮的段还要和点亮的（ink）分得开，不加到 3:1
    meterOff = Ink.copy(alpha = 0.36f),
    guide = Ink.copy(alpha = 0.62f),
    scaleTrack = Ink.copy(alpha = 0.62f),
    barInactive = Color(0xFF8A867D),
    dimBackground = DefaultColors.dimBackground,
    dimReading = Color(0xFFE0B83A),
    dimHint = Color(0xFFB4B8C0),
    seriesX = Color(0xFFA8360A),
    seriesY = Color(0xFF1557AC),
    seriesZ = Color(0xFF0F6430),
    referenceBand = Color(0xFF77736A),
    viewfinder = DefaultColors.viewfinder,
    onViewfinder = Color(0xFFD9DAE3),
    trackOnInk = Color(0xFF8F9BBD),
    switchOff = Color(0xFF8A867D),
)

/*
 * 分类色的两次调整，同色相的次要文字色都没有变：
 * - v2 设计稿把彩度降了一档（约 80%），明度不变。
 *   v1：光学 #FFD23F、声学 #FF8A65、运动 #B9A7FF、尺寸 #7EE0B8、位置 #7CC4FF、无线 #FF9ECF、设备 #CBD5E1。
 * - v3 把七个色拉到同一档明度和彩度（OKLCH L 0.835、C 0.06；黄色天生更亮，L 0.87、C 0.08；设备本体是灰，C 0.012），
 *   只留色相不同：带一点灰，放在一起不再有哪一个跳出来。
 *   v2：光学 #F7D46C、声学 #F19376、运动 #B8ABF1、尺寸 #91DCBB、位置 #8BC3F2、无线 #F4A6CC、设备 #CDD5DE。
 * 「尺寸」是后来拆掉的尺寸与角度，那一对绿先留给综合，后来综合和惯性对调：现在惯性是绿、综合是紫。
 *
 * v3 同时调了上面的固定颜色，整体变柔：
 * - 页面底色和卡片从冷灰配纯白（#F2F4F7 / #FFFFFF）换成同一点暖色相的暖白（#F4F2EE / #FEFCF9），底槽、图形里的灰跟着变暖；
 * - 文字用的深色从近黑（#14181F）换成深靛蓝（#2A2E47）；
 * - 大面积的深色块不再用文字色，单独用浅一档的灰蓝 inkFill（#41517C）；
 * - 警示红略降彩度（#CE2C31 → #C43F3E）。
 */
internal val DefaultCategoryColors = CategoryColors(
    light = CategoryColor(Color(0xFFE8D397), Color(0xFF3D3206)),
    sound = CategoryColor(Color(0xFFEDBCAD), Color(0xFF47190B)),
    motion = CategoryColor(Color(0xFFA5D6BF), Color(0xFF0D3B28)),
    position = CategoryColor(Color(0xFFA9CEEE), Color(0xFF0B2F4D)),
    wireless = CategoryColor(Color(0xFFE8BACF), Color(0xFF4D0F30)),
    other = CategoryColor(Color(0xFFC9C2ED), Color(0xFF251A57)),
    device = CategoryColor(Color(0xFFC3CAD1), Color(0xFF1F2937)),
)
