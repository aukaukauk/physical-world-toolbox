package dev.toolbox.feature.category

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.components.CompassNeedleGlyph
import dev.toolbox.ui.components.DriftingDotGlyph
import dev.toolbox.ui.components.EqualizerBarsGlyph
import dev.toolbox.ui.components.PulseDotGlyph
import dev.toolbox.ui.components.SignalBarsGlyph
import dev.toolbox.ui.components.SpinningSquareGlyph
import dev.toolbox.ui.components.SwayingAngleGlyph

/**
 * 分类 → 循环小图形。首页色块用默认大小（34），分类页头部用 [large]（52，和原型声音页头部的大号竖条一样高）。
 * 首页和分类页共用，保证同一个分类在两处是同一个图形。
 */
@Composable
fun CategoryGlyph(category: Category, modifier: Modifier = Modifier, large: Boolean = false) {
    val size = if (large) 52.dp else 34.dp
    when (category) {
        Category.LIGHT_COLOR -> PulseDotGlyph(modifier, size = size)
        Category.SOUND ->
            if (large) {
                EqualizerBarsGlyph(modifier, barCount = 5, barWidth = 8.dp, barGap = 5.dp, height = 52.dp)
            } else {
                EqualizerBarsGlyph(modifier)
            }
        Category.MOTION -> DriftingDotGlyph(modifier, size = size)
        Category.SIZE_ANGLE -> SwayingAngleGlyph(modifier, size = size)
        Category.POSITION -> CompassNeedleGlyph(modifier, size = size)
        Category.WIRELESS -> SignalBarsGlyph(modifier, size = size)
        // 方框比别的图形「重」，大号也只放到 40，视觉上和其余几个一样大
        Category.DEVICE -> SpinningSquareGlyph(modifier, size = if (large) 40.dp else 26.dp)
    }
}
