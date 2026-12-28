package dev.toolbox.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.PressScaleIndication
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.haptics.ToolboxHaptics
import dev.toolbox.ui.haptics.rememberToolboxHaptics

internal val LocalToolboxColors = staticCompositionLocalOf { DefaultColors }
internal val LocalCategoryColors = staticCompositionLocalOf { DefaultCategoryColors }
internal val LocalToolboxTypography = staticCompositionLocalOf { DefaultTypography }
internal val LocalToolboxShapes = staticCompositionLocalOf { DefaultShapes }

/**
 * 当前是否处于「减少动态效果」。一般不用直接读它，用 [ToolboxTheme.motion] 里的规格即可。
 * 由 [ToolboxTheme] 根据系统的 animator duration scale 提供，并随设置实时更新。
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

/** 三轴曲线要不要再用线型区分，见 [Appearance.lineStyles]。只有曲线组件读它。 */
internal val LocalLineStyles = staticCompositionLocalOf { false }

/**
 * 设置页里影响整个界面的几项。
 *
 * @property haptics 触感反馈。关掉以后界面上的触感（包括系统控件长按的那一下）都不出，工具自己的马达不受影响。
 * @property highContrast 用高对比度配色。
 * @property lineStyles 三轴曲线除了颜色再用实线、虚线、点线区分。
 */
@Immutable
data class Appearance(
    val haptics: Boolean = true,
    val highContrast: Boolean = false,
    val lineStyles: Boolean = false,
)

/** 触感关掉时用的：什么也不做。 */
private object NoHapticFeedback : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

/**
 * App 的主题。整个界面（包括每个 Activity 的 setContent）都要包在它里面。
 *
 * - 固定的浅色配色，不用 dynamic color；设置里可以换成高对比度的一套。
 * - 同时设好 Material 3 的配色和圆角，这样偶尔用到的 Material 组件也不会跑出别的颜色。
 * - 默认的点击反馈换成按下缩放（[PressScaleIndication]），不用水波纹。
 * - 提供触感入口 [LocalToolboxHaptics]（预览里是空实现）。
 *
 * @param reducedMotion 是否关闭全部动画。默认跟随系统；预览和组件展示页可以手动指定。
 * @param appearance 设置页里的触感、高对比度和线型。
 */
@Composable
fun ToolboxTheme(
    reducedMotion: Boolean = rememberSystemReducedMotion(),
    appearance: Appearance = Appearance(),
    content: @Composable () -> Unit,
) {
    val colors = if (appearance.highContrast) HighContrastColors else DefaultColors
    val motion = remember(reducedMotion) { ToolboxMotion(reducedMotion) }
    val feedback = if (appearance.haptics) LocalHapticFeedback.current else NoHapticFeedback
    val haptics = rememberToolboxHaptics(feedback)
    MaterialTheme(
        colorScheme = MaterialColors,
        shapes = MaterialShapes,
    ) {
        CompositionLocalProvider(
            LocalToolboxColors provides colors,
            LocalCategoryColors provides DefaultCategoryColors,
            LocalToolboxTypography provides DefaultTypography,
            LocalToolboxShapes provides DefaultShapes,
            LocalReducedMotion provides reducedMotion,
            LocalToolboxMotion provides motion,
            LocalLineStyles provides appearance.lineStyles,
            LocalHapticFeedback provides feedback,
            LocalToolboxHaptics provides haptics,
            LocalIndication provides PressScaleIndication,
            LocalContentColor provides colors.ink,
            LocalTextStyle provides DefaultTypography.body,
            content = content,
        )
    }
}

internal val LocalToolboxMotion = staticCompositionLocalOf { ToolboxMotion(reduced = false) }

/** 主题取值入口：`ToolboxTheme.colors.ink`、`ToolboxTheme.categories.sound.container` 等。 */
object ToolboxTheme {
    val colors: ToolboxColors
        @Composable @ReadOnlyComposable get() = LocalToolboxColors.current

    val categories: CategoryColors
        @Composable @ReadOnlyComposable get() = LocalCategoryColors.current

    val typography: ToolboxTypography
        @Composable @ReadOnlyComposable get() = LocalToolboxTypography.current

    val shapes: ToolboxShapes
        @Composable @ReadOnlyComposable get() = LocalToolboxShapes.current

    val motion: ToolboxMotion
        @Composable @ReadOnlyComposable get() = LocalToolboxMotion.current

    /** 触感入口（`ui/haptics`）：`ToolboxTheme.haptics.perform(HapticKind.CONFIRM, "…")`。规则见 `AGENTS.md`。 */
    val haptics: ToolboxHaptics
        @Composable @ReadOnlyComposable get() = LocalToolboxHaptics.current
}

/** Material 3 配色映射到本主题的固定颜色。 */
private val MaterialColors = lightColorScheme(
    primary = DefaultColors.inkFill,
    onPrimary = DefaultColors.onInk,
    primaryContainer = DefaultColors.inkFill,
    onPrimaryContainer = DefaultColors.onInk,
    secondary = DefaultColors.inkSecondary,
    onSecondary = DefaultColors.onInk,
    secondaryContainer = DefaultColors.track,
    onSecondaryContainer = DefaultColors.ink,
    tertiary = DefaultColors.inkFill,
    onTertiary = DefaultColors.onInk,
    background = DefaultColors.background,
    onBackground = DefaultColors.ink,
    surface = DefaultColors.card,
    onSurface = DefaultColors.ink,
    surfaceVariant = DefaultColors.track,
    onSurfaceVariant = DefaultColors.inkSecondary,
    surfaceContainerLowest = DefaultColors.card,
    surfaceContainerLow = DefaultColors.card,
    surfaceContainer = DefaultColors.card,
    surfaceContainerHigh = DefaultColors.card,
    surfaceContainerHighest = DefaultColors.track,
    inverseSurface = DefaultColors.inkFill,
    inverseOnSurface = DefaultColors.onInk,
    error = DefaultColors.alert,
    onError = DefaultColors.onAlert,
    errorContainer = DefaultColors.alert,
    onErrorContainer = DefaultColors.onAlert,
    outline = DefaultColors.inkSecondary,
    outlineVariant = DefaultColors.track,
    scrim = DefaultColors.ink,
)

private val MaterialShapes = Shapes(
    extraSmall = SmoothCornerShape(14.dp),
    small = SmoothCornerShape(18.dp),
    medium = SmoothCornerShape(22.dp),
    large = SmoothCornerShape(28.dp),
    extraLarge = SmoothCornerShape(36.dp),
)
