package dev.toolbox.feature.spectrum

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 频谱图画成的小图：一个格子一个像素，横向是频段，纵向是时间，第一行在最上面，画的时候再放大、抹平格子的边。
 * 三万多个格子只有一条绘制命令；来了新的一行才重填。只在主线程用，一张图一份。
 */
internal class SpectrogramImage {
    private val pixels = IntArray(COLUMNS * ROWS)
    private val bitmap = createBitmap(COLUMNS, ROWS)
    private val image = bitmap.asImageBitmap()
    private var filled: Spectrogram? = null
    private var filledInk = Color.Unspecified

    /**
     * @param ink 最响时的颜色，越轻越淡；没有数据的格子不画。
     * @param alpha 整张图的不透明度（淡入淡出用）。
     */
    fun draw(scope: DrawScope, spectrogram: Spectrogram, ink: Color, alpha: Float) {
        if (spectrogram !== filled || ink != filledInk) fill(spectrogram, ink)
        scope.drawImage(
            image,
            dstSize = IntSize(scope.size.width.roundToInt(), scope.size.height.roundToInt()),
            alpha = alpha,
            filterQuality = FilterQuality.Low,
        )
    }

    private fun fill(spectrogram: Spectrogram, ink: Color) {
        val rgb = ink.toArgb() and 0xFFFFFF
        pixels.fill(rgb)
        for (r in 0 until min(spectrogram.rows.size, ROWS)) {
            val row = spectrogram.rows[r]
            for (c in 0 until COLUMNS) {
                pixels[r * COLUMNS + c] = ((SpectrumMath.shade(row[c]) * 255).roundToInt() shl 24) or rgb
            }
        }
        bitmap.setPixels(pixels, 0, COLUMNS, 0, 0, COLUMNS, ROWS)
        filled = spectrogram
        filledInk = ink
    }

    private companion object {
        const val COLUMNS = SpectrumMath.SPECTROGRAM_COLUMNS
        const val ROWS = SpectrumMath.SPECTROGRAM_ROWS
    }
}
