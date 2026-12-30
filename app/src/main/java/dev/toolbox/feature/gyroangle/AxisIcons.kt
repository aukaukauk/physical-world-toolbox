package dev.toolbox.feature.gyroangle

import androidx.compose.ui.graphics.vector.ImageVector
import dev.toolbox.core.measure.TurnAxis
import dev.toolbox.ui.components.circle
import dev.toolbox.ui.components.icon
import dev.toolbox.ui.components.roundRect

/** 三根转轴：竖着拿的手机，穿过它的一条线（或者正对着看的一个点）就是轴。画法和 `SourceIcons` 一样。 */
internal object AxisIcons {
    private const val W = 2.2f

    fun of(axis: TurnAxis): ImageVector = when (axis) {
        TurnAxis.X -> Across
        TurnAxis.Y -> Along
        TurnAxis.Z -> Through
    }

    private val Across: ImageVector by lazy {
        icon("AxisAcross") {
            stroke(W) {
                roundRect(7.5f, 4f, 9f, 16f, 2.2f)
                moveTo(1.8f, 12f); lineTo(22.2f, 12f)
            }
        }
    }

    private val Along: ImageVector by lazy {
        icon("AxisAlong") {
            stroke(W) {
                roundRect(7f, 5.5f, 10f, 13f, 2.2f)
                moveTo(12f, 1.4f); lineTo(12f, 22.6f)
            }
        }
    }

    private val Through: ImageVector by lazy {
        icon("AxisThrough") {
            stroke(W) { roundRect(7f, 3.5f, 10f, 17f, 2.2f) }
            fill { circle(12f, 12f, 2.4f) }
        }
    }
}
