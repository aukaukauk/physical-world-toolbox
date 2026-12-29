package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Hsl
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.camera.YuvMean
import kotlin.math.pow
import kotlin.math.roundToInt

/** 取样区域的曝光情况：太暗、接近过曝时颜色不可靠。 */
enum class SampleExposure { OK, DARK, BRIGHT }

/** 复制颜色用的写法：点哪种读数就复制哪种（见 [ColorPickMath.copyText]）。 */
enum class ColorFormat { HEX, RGB, HSL }

/** 取色的纯计算：取样平滑、文字格式、取色历史。 */
internal object ColorPickMath {

    /**
     * 取样区域：画面中心的正方形，边长是短边的 12%。取景框里的取样圈（56 dp）在 360–430 dp 宽的屏上
     * 大约覆盖短边的 15–18%，取样区比圈的内径略小，避开圈的白边附近。
     */
    const val SAMPLE_FRACTION = 0.12f

    /** 指数平滑：新一帧占 35%，约 5 帧（不到 0.2 s）跟上变化，同时压住噪声。 */
    const val SMOOTHING = 0.35

    /** [SMOOTHING] 是按隔这么久来一帧定的（每秒 30 帧）。 */
    private const val SMOOTHING_STEP_NANOS = 1e9 / 30

    /** 隔了 [nanos] 才来的一帧占多少：按时间折算，帧率高低不影响颜色跟上来的快慢。 */
    fun smoothingWeight(nanos: Long): Double = 1 - (1 - SMOOTHING).pow(nanos.coerceAtLeast(0) / SMOOTHING_STEP_NANOS)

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

    fun percentText(fraction: Double): String = "${percent(fraction)}%"

    /** RGB 三个分量各自的文字：「94」「141」「181」。 */
    fun rgbParts(c: Rgb): List<String> = listOf(c.r.toString(), c.g.toString(), c.b.toString())

    /**
     * HSL 三个分量各自的数：「207」「38」「53」，取整和复制的一样。单位（° % %）写在卡上的字母旁边，
     * 三列都是不超过三位的数，和 RGB 那张卡一样宽。
     */
    fun hslParts(h: Hsl): List<String> = listOf(hueDegrees(h).toString(), percent(h.s).toString(), percent(h.l).toString())

    /**
     * 复制到剪贴板的文字，用 CSS 的写法，能直接粘进样式表和常见设计工具的颜色框：
     * 「#0876E9」「rgb(8, 118, 233)」「hsl(211, 93%, 47%)」。
     * HSL 的取整和页面上显示的一样（色相取整后 360° 算 0°，饱和度、明度取整到 1%），复制的和看到的是同一组数。
     */
    fun copyText(c: Rgb, format: ColorFormat): String = when (format) {
        ColorFormat.HEX -> c.hex
        ColorFormat.RGB -> "rgb(${c.r}, ${c.g}, ${c.b})"
        ColorFormat.HSL -> {
            val h = ColorMath.rgbToHsl(c)
            "hsl(${hueDegrees(h)}, ${percent(h.s)}%, ${percent(h.l)}%)"
        }
    }

    private fun hueDegrees(h: Hsl): Int = h.h.roundToInt() % 360

    private fun percent(fraction: Double): Int = (fraction * 100).roundToInt()

    /** 存盘的写法：不带「#」的六位十六进制，逗号隔开，最新的在前，例如「5E8DB5,C9A46B」。 */
    fun encodeHistory(history: List<Rgb>): String = history.take(HISTORY_MAX).joinToString(",") { it.hex.removePrefix("#") }

    /** 读回 [encodeHistory] 存的字符串。看不懂的项跳过（文件被改坏也不崩），最多 [HISTORY_MAX] 个。 */
    fun decodeHistory(text: String?): List<Rgb> {
        if (text.isNullOrBlank()) return emptyList()
        return text.split(",").mapNotNull { item ->
            val v = item.trim()
            if (v.length != 6 || !v.all { it in '0'..'9' || it.uppercaseChar() in 'A'..'F' }) return@mapNotNull null
            val n = v.toInt(16)
            Rgb(n shr 16 and 0xFF, n shr 8 and 0xFF, n and 0xFF)
        }.take(HISTORY_MAX)
    }

    /** 新取的颜色放最前面；和最前面那个一样就不重复记；最多 [HISTORY_MAX] 个。 */
    fun pushHistory(history: List<Rgb>, c: Rgb): List<Rgb> {
        if (history.firstOrNull() == c) return history
        return (listOf(c) + history).take(HISTORY_MAX)
    }
}
