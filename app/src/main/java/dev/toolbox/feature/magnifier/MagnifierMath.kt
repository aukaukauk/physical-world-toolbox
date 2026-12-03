package dev.toolbox.feature.magnifier

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 冻结画面的放大和平移（以画面中心为原点，像素）：屏幕上的点 = 中心 + 平移 + 倍数 × (画面上的点 − 中心)。
 */
data class FrozenView(val scale: Float = 1f, val offsetX: Float = 0f, val offsetY: Float = 0f)

/** 放大镜的纯计算：倍数档位、双指缩放、冻结画面的平移范围。 */
internal object MagnifierMath {

    /** 冻结画面上最多再放大几倍（截图是屏幕分辨率，再大只是像素块）。 */
    const val FROZEN_MAX = 8f

    /** 步进器的档位。超过设备最大倍数的档位不用，最大倍数本身算最后一档。 */
    private val LADDER = floatArrayOf(1f, 1.5f, 2f, 3f, 4f, 5f, 6f, 8f, 10f, 15f, 20f, 30f, 40f, 50f, 60f, 80f, 100f)

    /** 两个倍数差不到 1% 算相同（相机报告的倍数有浮点误差）。 */
    private const val SAME = 1.01f

    /** 放大一档：比当前大的下一个档位，不超过 [max]。已经到头返回 null。 */
    fun stepUp(current: Float, max: Float): Float? {
        if (current * SAME >= max) return null
        val next = LADDER.firstOrNull { it > current * SAME } ?: max
        return next.coerceAtMost(max)
    }

    /** 缩小一档：比当前小的上一个档位，不小于 1×。已经到头返回 null。 */
    fun stepDown(current: Float, min: Float = 1f): Float? {
        if (current <= min * SAME) return null
        val prev = LADDER.lastOrNull { it * SAME < current } ?: min
        return prev.coerceAtLeast(min)
    }

    /** 双指缩放：乘上这一帧手势的缩放量，夹到范围里。 */
    fun pinch(current: Float, factor: Float, max: Float, min: Float = 1f): Float {
        if (!factor.isFinite() || factor <= 0f) return current
        return (current * factor).coerceIn(min, maxOf(min, max))
    }

    /**
     * 冻结画面上的双指缩放和拖动。缩放以手指中点为中心（手指下面的内容不动），再加上拖动，
     * 最后把平移夹到画面不露出空边的范围里。
     *
     * @param centroidX / centroidY 手指中点，相对画面中心。
     */
    fun transform(
        view: FrozenView,
        zoom: Float,
        panX: Float,
        panY: Float,
        centroidX: Float,
        centroidY: Float,
        width: Float,
        height: Float,
    ): FrozenView {
        val scale = pinch(view.scale, zoom, FROZEN_MAX)
        val z = scale / view.scale
        val x = centroidX * (1 - z) + z * view.offsetX + panX
        val y = centroidY * (1 - z) + z * view.offsetY + panY
        return clamp(FrozenView(scale, x, y), width, height)
    }

    /** 只改倍数（步进器），以画面中心为中心。 */
    fun rescale(view: FrozenView, scale: Float, width: Float, height: Float): FrozenView {
        val s = scale.coerceIn(1f, FROZEN_MAX)
        val z = s / view.scale
        return clamp(FrozenView(s, view.offsetX * z, view.offsetY * z), width, height)
    }

    /** 平移最多到画面边缘贴住取景框边缘：|平移| ≤ (倍数 − 1) × 尺寸 / 2。 */
    fun clamp(view: FrozenView, width: Float, height: Float): FrozenView {
        val mx = (view.scale - 1) * width / 2
        val my = (view.scale - 1) * height / 2
        return view.copy(offsetX = view.offsetX.coerceIn(-mx, mx), offsetY = view.offsetY.coerceIn(-my, my))
    }

    /** 「2.0」「1.5」；10 倍以上取整「15」。 */
    fun formatZoom(ratio: Float): String =
        if (ratio < 10f) String.format(Locale.ROOT, "%.1f", ratio) else ratio.roundToInt().toString()
}
