package dev.toolbox.feature.metronome

import androidx.compose.ui.graphics.vector.ImageVector
import dev.toolbox.ui.components.IconScope
import dev.toolbox.ui.components.icon

/**
 * 细分的音符图标，画布 40 × 40。一拍里有几下就画几个符头，几条横梁按拍号的单位：
 * 四分音符为一拍时依次是四分、八分、三连音、十六分；八分音符为一拍时各多一条，一个的画符尾。
 * 几个图标的符头在同一高度，摆成一排时对得齐，所以三连音的「3」不参与居中。
 */
internal object NoteIcons {
    private val quarter by lazy { Division.entries.map { note(it, beams = if (it == Division.NONE) 0 else if (it == Division.FOUR) 2 else 1) } }
    private val eighth by lazy { Division.entries.map { note(it, beams = if (it == Division.NONE) 1 else if (it == Division.FOUR) 3 else 2) } }

    /** 顺序对应 [Division]。 */
    fun of(meter: Meter): List<ImageVector> = if (meter.unit == 8) eighth else quarter

    private fun note(division: Division, beams: Int): ImageVector = icon("Note${division.ticks}x$beams", viewport = 40f) {
        val n = division.ticks
        val step = if (n == 4) 9.4f else 11.6f
        // 从最左的符头到最右的符干
        val left = (40f - (n - 1) * step - 2 * HEAD_X) / 2
        val stems = List(n) { left + it * step + 2 * HEAD_X - STEM / 2 }
        for (x in stems) {
            head(x + STEM / 2 - HEAD_X)
            bar(x - STEM / 2, TOP, x + STEM / 2, BOTTOM - HEAD_Y)
        }
        if (n > 1) {
            for (b in 0 until beams) {
                val y = TOP + b * BEAM_STEP
                bar(stems.first() - STEM / 2, y, stems.last() + STEM / 2, y + BEAM)
            }
        } else if (beams > 0) {
            flag(stems.first() - STEM / 2)
        }
        if (n == 3) three(stems[1] - 2.4f)
    }

    /** 斜着的椭圆符头，[cx] 是中心。 */
    private fun IconScope.head(cx: Float) = fill {
        val cy = BOTTOM - HEAD_Y
        moveTo(cx - HEAD_X * 0.94f, cy + HEAD_X * 0.34f)
        arcTo(HEAD_X, HEAD_Y, HEAD_TILT, isMoreThanHalf = false, isPositiveArc = true, x1 = cx + HEAD_X * 0.94f, y1 = cy - HEAD_X * 0.34f)
        arcTo(HEAD_X, HEAD_Y, HEAD_TILT, isMoreThanHalf = false, isPositiveArc = true, x1 = cx - HEAD_X * 0.94f, y1 = cy + HEAD_X * 0.34f)
        close()
    }

    private fun IconScope.bar(x0: Float, y0: Float, x1: Float, y1: Float) = fill {
        moveTo(x0, y0)
        lineTo(x1, y0)
        lineTo(x1, y1)
        lineTo(x0, y1)
        close()
    }

    /** 单个八分音符的符尾，从符干顶上往右下弯。 */
    private fun IconScope.flag(x: Float) = fill {
        moveTo(x, TOP)
        lineTo(x + STEM, TOP)
        curveTo(x + STEM + 0.6f, TOP + 4.6f, x + 8f, TOP + 6f, x + 6.2f, TOP + 13f)
        curveTo(x + 6.2f, TOP + 8.6f, x + 3.6f, TOP + 7f, x, TOP + 6.4f)
        close()
    }

    /** 三连音上面的小「3」。 */
    private fun IconScope.three(cx: Float) = stroke(1.4f) {
        moveTo(cx - 1.8f, 2.6f)
        lineTo(cx + 1.7f, 2.6f)
        lineTo(cx - 0.2f, 5f)
        curveTo(cx + 2.8f, 4.9f, cx + 2.8f, 8.6f, cx, 8.6f)
        curveTo(cx - 0.8f, 8.6f, cx - 1.5f, 8.3f, cx - 1.9f, 7.7f)
    }

    private const val TOP = 11f
    private const val BOTTOM = 32.5f
    private const val HEAD_X = 4.2f
    private const val HEAD_Y = 3f
    private const val HEAD_TILT = -20f
    private const val STEM = 1.8f
    private const val BEAM = 2.8f
    private const val BEAM_STEP = 4.7f
}
