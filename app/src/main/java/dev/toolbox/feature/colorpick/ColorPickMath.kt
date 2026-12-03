package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.Hsl
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.camera.YuvMean
import kotlin.math.roundToInt

/** 取样区域的曝光情况：太暗、接近过曝时颜色不可靠。 */
enum class SampleExposure { OK, DARK, BRIGHT }

/** 色彩侦测的纯计算：取样平滑、文字格式、取色历史。 */
internal object ColorPickMath {

    /**
     * 取样区域：画面中心的正方形，边长是短边的 12%。取景框里的取样圈（56 dp）在 360–430 dp 宽的屏上
     * 大约覆盖短边的 15–18%，取样区比圈的内径略小，避开圈的白边附近。
     */
    const val SAMPLE_FRACTION = 0.12f

    /** 指数平滑：新一帧占 35%，约 5 帧（不到 0.2 s）跟上变化，同时压住噪声。 */
    const val SMOOTHING = 0.35

    /** 文字每秒最多更新 8 次。 */
    const val PUBLISH_INTERVAL_NANOS = 125_000_000L

    const val HISTORY_MAX = 8

    /** 平均亮度（Y，0..255）低于它算太暗：噪声大，颜色偏差明显。 */
    const val DARK_Y = 28.0

    /** 高于它算接近过曝：亮的通道被削顶，颜色发白。 */
    const val BRIGHT_Y = 245.0

    fun smooth(previous: YuvMean?, next: YuvMean, weight: Double = SMOOTHING): YuvMean {
        if (previous == null || previous.count == 0 || previous.y.isNaN()) return next
        val keep = 1 - weight
        return YuvMean(
            y = previous.y * keep + next.y * weight,
            u = previous.u * keep + next.u * weight,
            v = previous.v * keep + next.v * weight,
            count = next.count,
        )
    }

    fun exposure(luma: Double?): SampleExposure = when {
        luma == null -> SampleExposure.OK
        luma < DARK_Y -> SampleExposure.DARK
        luma > BRIGHT_Y -> SampleExposure.BRIGHT
        else -> SampleExposure.OK
    }

    /** 「94 141 181」 */
    fun rgbText(c: Rgb): String = "${c.r} ${c.g} ${c.b}"

    /** 「205° 42%」：色相和饱和度（原稿的写法）；明度另外显示。 */
    fun hueSaturationText(h: Hsl): String = "${h.h.roundToInt() % 360}° ${(h.s * 100).roundToInt()}%"

    fun percentText(fraction: Double): String = "${(fraction * 100).roundToInt()}%"

    /** 新取的颜色放最前面；和最前面那个一样就不重复记；最多 [HISTORY_MAX] 个。 */
    fun pushHistory(history: List<Rgb>, c: Rgb): List<Rgb> {
        if (history.firstOrNull() == c) return history
        return (listOf(c) + history).take(HISTORY_MAX)
    }
}
