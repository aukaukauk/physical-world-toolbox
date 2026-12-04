package dev.toolbox.feature.ruler

import dev.toolbox.core.measure.NO_READING_TEXT
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 直尺的单位：毫米（刻度标厘米）或英寸。 */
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

/**
 * 校准用的参照物。卡片是 ISO/IEC 7810 ID-1 尺寸（银行卡、身份证、公交卡都是）：85.60 × 53.98 mm。
 * [CUSTOM] 的长度由用户填（例如拿一把真的尺子对 50 mm）。
 */
enum class CalibrationReference(val mm: Float?) {
    CARD_LONG(85.60f),
    CARD_SHORT(53.98f),
    CUSTOM(null),
}

/** 换算用的屏幕密度从哪来。 */
enum class ScaleSource {
    /** 用户用参照物校准过。 */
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
 * @property systemDpi 系统报告的纵向密度（[RulerDisplay.ydpi]），给页面显示「系统报告 420 dpi」。
 * @property calibratedPxPerMm 存着的校准值；没有校准为 null。
 */
data class RulerScale(
    val pxPerMm: Float,
    val source: ScaleSource,
    val systemDpi: Float,
    val calibratedPxPerMm: Float? = null,
) {
    val dpi: Float get() = pxPerMm * RulerMath.MM_PER_INCH
}

/** 直尺的纯计算：像素和毫米的换算、校准、刻度、读数格式。不依赖 Android。 */
object RulerMath {

    const val MM_PER_INCH = 25.4f

    /** 认为可信的物理密度范围（dpi）。手机屏幕大约 250–600 dpi，平板 130–350；这个范围外的系统报告不用。 */
    const val MIN_PLAUSIBLE_DPI = 72f
    const val MAX_PLAUSIBLE_DPI = 2000f

    /** 校准结果和系统给的密度最多差这么多倍，再多多半是横线没拖到位或参照物不对。 */
    const val MAX_CALIBRATION_RATIO = 1.6f

    /** 自定长度的范围和步长（毫米）。 */
    const val MIN_CUSTOM_MM = 10f
    const val MAX_CUSTOM_MM = 200f
    const val CUSTOM_STEP_MM = 0.5f
    const val DEFAULT_CUSTOM_MM = 50f

    /** 参照物要比直尺区短这么多（倍）才算放得下：没校准时系统报告的密度可能差几个百分点。 */
    const val FIT_MARGIN = 1.08f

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
            calibrated != null -> RulerScale(calibrated, ScaleSource.CALIBRATED, display.ydpi, calibrated)
            system != null -> RulerScale(system, ScaleSource.SYSTEM, display.ydpi)
            else -> RulerScale(
                pxPerMmFromDpi(display.densityDpi.toFloat()) ?: (DEFAULT_DPI / MM_PER_INCH),
                ScaleSource.FALLBACK,
                display.ydpi,
            )
        }
    }

    /**
     * 按参照物校准：横线离零线 [linePx] 像素处对上了 [referenceMm] 毫米长的东西 → 每毫米多少像素。
     * 结果不可信（见 [isPlausibleCalibration]）时为 null。
     */
    fun calibrate(linePx: Float, referenceMm: Float, display: RulerDisplay): Float? {
        if (!linePx.isFinite() || !referenceMm.isFinite() || linePx <= 0f || referenceMm <= 0f) return null
        val pxPerMm = linePx / referenceMm
        return pxPerMm.takeIf { isPlausibleCalibration(it, display) }
    }

    /**
     * 校准值可信：在 [MIN_PLAUSIBLE_DPI]..[MAX_PLAUSIBLE_DPI] 里，并且和系统报告的物理密度（ydpi）或界面密度档
     * （densityDpi）之一相差不到 [MAX_CALIBRATION_RATIO] 倍。两个都比：有的机型 ydpi 报得离谱，正是要校准的时候，
     * 而界面密度档总在真实密度附近。两个都不可信时只看范围。
     */
    fun isPlausibleCalibration(pxPerMm: Float, display: RulerDisplay): Boolean {
        if (!pxPerMm.isFinite()) return false
        val dpi = dpiOf(pxPerMm)
        if (dpi < MIN_PLAUSIBLE_DPI || dpi > MAX_PLAUSIBLE_DPI) return false
        val anchors = listOfNotNull(pxPerMmFromDpi(display.ydpi), pxPerMmFromDpi(display.densityDpi.toFloat()))
        return anchors.isEmpty() || anchors.any { withinRatio(pxPerMm, it) }
    }

    private fun withinRatio(a: Float, b: Float): Boolean {
        val ratio = a / b
        return ratio <= MAX_CALIBRATION_RATIO && ratio >= 1f / MAX_CALIBRATION_RATIO
    }

    /** 校准结果比系统报告大多少（比例，+0.02 表示系统报告的长度短了 2%）。 */
    fun deviation(calibratedPxPerMm: Float, systemPxPerMm: Float): Float = calibratedPxPerMm / systemPxPerMm - 1f

    /** 屏幕的键：物理分辨率，短边在前（「1080x2400」）。转屏不变；换分辨率档位、折叠屏换屏时变。 */
    fun displayKey(widthPx: Int, heightPx: Int): String = "${min(widthPx, heightPx)}x${max(widthPx, heightPx)}"

    /** 直尺区能量的最大长度（毫米）。 */
    fun maxLengthMm(usablePx: Float, pxPerMm: Float): Float =
        if (usablePx.isFinite() && usablePx > 0f && pxPerMm > 0f) usablePx / pxPerMm else 0f

    /** 参照物在直尺区里放得下（留了 [FIT_MARGIN] 的余量）。 */
    fun fits(referenceMm: Float, usablePx: Float, pxPerMm: Float): Boolean =
        referenceMm * pxPerMm * FIT_MARGIN <= usablePx

    /** 默认的参照物：放得下卡片长边就用长边（越长越准），否则短边，都放不下就自定长度。 */
    fun defaultReference(usablePx: Float, pxPerMm: Float): CalibrationReference = when {
        fits(CalibrationReference.CARD_LONG.mm!!, usablePx, pxPerMm) -> CalibrationReference.CARD_LONG
        fits(CalibrationReference.CARD_SHORT.mm!!, usablePx, pxPerMm) -> CalibrationReference.CARD_SHORT
        else -> CalibrationReference.CUSTOM
    }

    /** 自定长度加减一步（0.5 mm），夹在范围里。用整数运算，免得 0.5 的步长累积误差。 */
    fun stepCustom(currentMm: Float, steps: Int): Float {
        val halves = (currentMm / CUSTOM_STEP_MM).roundToInt() + steps
        return (halves * CUSTOM_STEP_MM).coerceIn(MIN_CUSTOM_MM, MAX_CUSTOM_MM)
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

    /** 参照物长度：两位小数（「85.60」）。 */
    fun formatReference(mm: Float): String = String.format(Locale.ROOT, "%.2f", mm)

    /** dpi：一位小数（「411.8」）。 */
    fun formatDpi(dpi: Float): String =
        if (dpi.isFinite()) String.format(Locale.ROOT, "%.1f", dpi) else NO_READING_TEXT

    /** 比例写成带符号的百分数，一位小数（「+1.9%」「−2.0%」），负号用 U+2212。 */
    fun formatPercent(ratio: Float): String {
        if (!ratio.isFinite()) return NO_READING_TEXT
        val tenths = (ratio * 1000f).roundToInt()
        val body = String.format(Locale.ROOT, "%.1f%%", kotlin.math.abs(tenths) / 10f)
        return when {
            tenths > 0 -> "+$body"
            tenths < 0 -> "−$body"
            else -> body
        }
    }

    private const val SIXTEENTHS = 16f

    /** 系统什么都没给时的兜底密度：Android 的基准 160 dpi 太小，手机常见 400 左右。 */
    private const val DEFAULT_DPI = 400f
}
