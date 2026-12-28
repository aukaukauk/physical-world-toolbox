package dev.toolbox.feature.ruler

import dev.toolbox.core.measure.NO_READING_TEXT
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 刻度的单位：左边一排厘米（每格 1 mm），右边一排英寸。 */
enum class RulerUnit { MM, INCH }

/** 刻度的级别，从长到短。毫米尺用 MAJOR（厘米）、HALF（5 mm）、MINOR（1 mm）；英寸尺五级都用（1、1/2、1/4、1/8、1/16 英寸）。 */
enum class TickLevel { MAJOR, HALF, QUARTER, EIGHTH, MINOR }

/**
 * 一条刻度。
 *
 * @property mm 离零线的距离，毫米。
 * @property label 整厘米 / 整英寸处的数字；其余为 null。
 */
data class RulerTick(val mm: Float, val level: TickLevel, val label: Int?)

/** 两条测量线：上面一条、下面一条。 */
enum class RulerEdge { TOP, BOTTOM }

/** 读数放在哪：两条线中间；中间放不下时在下面那条线下面，再放不下就在上面那条线上面。 */
enum class ReadoutSpot { INSIDE, BELOW, ABOVE }

/** 换算用的屏幕密度从哪来。 */
enum class ScaleSource {
    /** 用户用一张卡片校准过。 */
    CALIBRATED,

    /** 系统报告的物理密度（`DisplayMetrics.ydpi`）。 */
    SYSTEM,

    /** 系统报告的物理密度明显不对（为 0、几十或几千），退回到界面缩放用的密度档（`densityDpi`），误差更大。 */
    FALLBACK,
}

/**
 * 当前屏幕的读数来源：系统报告的值，加上存起来的校准（键见 [RulerMath.displayKey]）。
 *
 * @property xdpi / ydpi 系统报告的横向 / 纵向物理密度（每英寸像素）。直尺竖着放，只用 [ydpi]。
 * @property densityDpi 界面缩放用的密度档（「显示大小」设置会改它），只在 [ydpi] 明显不对时兜底。
 * @property widthPx / heightPx 当前显示模式的物理分辨率，用来区分屏幕（折叠屏内外屏）和分辨率档位。
 */
data class RulerDisplay(
    val xdpi: Float,
    val ydpi: Float,
    val densityDpi: Int,
    val widthPx: Int,
    val heightPx: Int,
) {
    val key: String get() = RulerMath.displayKey(widthPx, heightPx)
}

/**
 * 换算比例：每毫米多少个屏幕像素。
 *
 * @property source 这个比例从哪来。
 */
data class RulerScale(val pxPerMm: Float, val source: ScaleSource)

/** 直尺的纯计算：像素和毫米的换算、校准、刻度、读数格式。不依赖 Android。 */
object RulerMath {

    const val MM_PER_INCH = 25.4f

    /** 认为可信的物理密度范围（dpi）。手机屏幕大约 250–600 dpi，平板 130–350；这个范围外的系统报告不用。 */
    const val MIN_PLAUSIBLE_DPI = 72f
    const val MAX_PLAUSIBLE_DPI = 2000f

    /** 校准结果和系统给的密度最多差这么多倍。 */
    const val MAX_CALIBRATION_RATIO = 1.6f

    /** 校准用的卡片：银行卡、身份证、公交卡都是 ISO/IEC 7810 ID-1，长边和短边（毫米）、圆角半径。 */
    const val CARD_LONG_MM = 85.60f
    const val CARD_SHORT_MM = 53.98f
    const val CARD_CORNER_MM = 3.18f

    /** 圆的直径最小这么多毫米。 */
    const val MIN_CIRCLE_MM = 3f

    /** 每毫米多少像素 → dpi。 */
    fun dpiOf(pxPerMm: Float): Float = pxPerMm * MM_PER_INCH

    /** dpi → 每毫米多少像素；不可信（非有限、超出 [MIN_PLAUSIBLE_DPI]..[MAX_PLAUSIBLE_DPI]）时为 null。 */
    fun pxPerMmFromDpi(dpi: Float): Float? =
        if (dpi.isFinite() && dpi >= MIN_PLAUSIBLE_DPI && dpi <= MAX_PLAUSIBLE_DPI) dpi / MM_PER_INCH else null

    /**
     * 这块屏幕现在用的换算比例：有校准用校准，否则用系统报告的 ydpi，ydpi 不可信时退回 densityDpi。
     * 校准值本身不可信（文件损坏、超出范围）时当作没有校准。
     */
    fun scaleFor(display: RulerDisplay, calibratedPxPerMm: Float?): RulerScale {
        val system = pxPerMmFromDpi(display.ydpi)
        val calibrated = calibratedPxPerMm?.takeIf { isPlausibleCalibration(it, display) }
        return when {
            calibrated != null -> RulerScale(calibrated, ScaleSource.CALIBRATED)
            system != null -> RulerScale(system, ScaleSource.SYSTEM)
            else -> RulerScale(
                pxPerMmFromDpi(display.densityDpi.toFloat()) ?: (DEFAULT_DPI / MM_PER_INCH),
                ScaleSource.FALLBACK,
            )
        }
    }

    /**
     * 校准能取的范围（每毫米多少像素）：系统报告的物理密度（ydpi）和界面密度档（densityDpi）里，较小的除以、较大的乘以
     * [MAX_CALIBRATION_RATIO]。两个都算：有的机型 ydpi 报得离谱，正是要校准的时候，而界面密度档总在真实密度附近。
     * 两个都不可信时只有 [MIN_PLAUSIBLE_DPI]..[MAX_PLAUSIBLE_DPI] 的限制。
     */
    fun calibrationRange(display: RulerDisplay): ClosedFloatingPointRange<Float> {
        val lowest = MIN_PLAUSIBLE_DPI / MM_PER_INCH
        val highest = MAX_PLAUSIBLE_DPI / MM_PER_INCH
        val anchors = listOfNotNull(pxPerMmFromDpi(display.ydpi), pxPerMmFromDpi(display.densityDpi.toFloat()))
        if (anchors.isEmpty()) return lowest..highest
        return max(lowest, anchors.min() / MAX_CALIBRATION_RATIO)..min(highest, anchors.max() * MAX_CALIBRATION_RATIO)
    }

    /** 校准值可信：在 [calibrationRange] 里。 */
    fun isPlausibleCalibration(pxPerMm: Float, display: RulerDisplay): Boolean =
        pxPerMm.isFinite() && pxPerMm in calibrationRange(display)

    /** 屏幕的键：物理分辨率，短边在前（「1080x2400」）。转屏不变；换分辨率档位、折叠屏换屏时变。 */
    fun displayKey(widthPx: Int, heightPx: Int): String = "${min(widthPx, heightPx)}x${max(widthPx, heightPx)}"

    /** 直尺区能量的最大长度（毫米）。 */
    fun maxLengthMm(usablePx: Float, pxPerMm: Float): Float =
        if (usablePx.isFinite() && usablePx > 0f && pxPerMm > 0f) usablePx / pxPerMm else 0f

    /** 手指按在 [mm] 处时拖哪条线：离哪条近就是哪条。两条线叠在一起时，按在上面拖上面那条，下面拖下面那条。 */
    fun edgeAt(mm: Float, topMm: Float, bottomMm: Float): RulerEdge =
        if (mm < (topMm + bottomMm) / 2f) RulerEdge.TOP else RulerEdge.BOTTOM

    /**
     * 读数放哪。各个量同一种单位（像素）。
     *
     * @param top / bottom 两条线的位置。
     * @param height 读数的高度。
     * @param gap 读数和线之间至少留多少。
     * @param area 直尺区的高度。
     */
    fun readoutSpot(top: Float, bottom: Float, height: Float, gap: Float, area: Float): ReadoutSpot = when {
        bottom - top >= height + 2f * gap -> ReadoutSpot.INSIDE
        bottom + gap + height <= area -> ReadoutSpot.BELOW
        else -> ReadoutSpot.ABOVE
    }

    /** 读数在 [spot] 时的顶边。 */
    fun readoutTop(spot: ReadoutSpot, top: Float, bottom: Float, height: Float, gap: Float): Float = when (spot) {
        ReadoutSpot.INSIDE -> (top + bottom - height) / 2f
        ReadoutSpot.BELOW -> bottom + gap
        ReadoutSpot.ABOVE -> top - gap - height
    }

    /**
     * 从零线到 [maxMm] 的刻度。毫米尺每 1 mm 一条，整厘米标数字；英寸尺每 1/16 英寸一条，整英寸标数字。
     * 零线本身也是一条（标 0）。
     */
    fun ticks(unit: RulerUnit, maxMm: Float): List<RulerTick> {
        if (!maxMm.isFinite() || maxMm < 0f) return emptyList()
        return when (unit) {
            RulerUnit.MM -> (0..floor(maxMm + 1e-4f).toInt()).map { i ->
                val level = when {
                    i % 10 == 0 -> TickLevel.MAJOR
                    i % 5 == 0 -> TickLevel.HALF
                    else -> TickLevel.MINOR
                }
                RulerTick(i.toFloat(), level, if (level == TickLevel.MAJOR) i / 10 else null)
            }
            RulerUnit.INCH -> {
                val step = MM_PER_INCH / SIXTEENTHS
                (0..floor(maxMm / step + 1e-4f).toInt()).map { i ->
                    val level = when {
                        i % 16 == 0 -> TickLevel.MAJOR
                        i % 8 == 0 -> TickLevel.HALF
                        i % 4 == 0 -> TickLevel.QUARTER
                        i % 2 == 0 -> TickLevel.EIGHTH
                        else -> TickLevel.MINOR
                    }
                    RulerTick(i * step, level, if (level == TickLevel.MAJOR) i / 16 else null)
                }
            }
        }
    }

    /** 读数：毫米一位小数（「63.5」），英寸两位小数（「2.50」）。非有限值写「—」。 */
    fun formatLength(mm: Float, unit: RulerUnit): String {
        if (!mm.isFinite()) return NO_READING_TEXT
        val v = max(mm, 0f)
        return when (unit) {
            RulerUnit.MM -> String.format(Locale.ROOT, "%.1f", v)
            RulerUnit.INCH -> String.format(Locale.ROOT, "%.2f", v / MM_PER_INCH)
        }
    }

    private const val SIXTEENTHS = 16f

    /** 系统什么都没给时的兜底密度：Android 的基准 160 dpi 太小，手机常见 400 左右。 */
    private const val DEFAULT_DPI = 400f
}
