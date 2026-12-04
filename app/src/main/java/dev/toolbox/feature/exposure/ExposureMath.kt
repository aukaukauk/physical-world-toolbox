package dev.toolbox.feature.exposure

import dev.toolbox.feature.light.LightMath
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** 算出的快门落在常用快门档的哪里。 */
enum class ShutterRange {
    /** 在 30 s 到 1/8000 s 之间。 */
    IN_RANGE,

    /** 需要比 30 s 还长（太暗）：显示 30，提示用 B 门或开大光圈、提高 ISO。 */
    TOO_DARK,

    /** 需要比 1/8000 s 还短（太亮）：显示 1/8000，提示收小光圈、降低 ISO 或加减光镜。 */
    TOO_BRIGHT,
}

/**
 * 一档标准快门。
 *
 * @property label 相机上印的写法：「1/250」「1/3」「0.5」「2.5」「30」，单位秒。
 * @property seconds 这一档的准确时间 2^(−k/3) 秒。
 */
data class StandardShutter(val label: String, val seconds: Double, val range: ShutterRange)

/**
 * 曝光计算的纯计算。照度到 EV 的换算和测光表共用 [LightMath]（入射式测光常数 C = 250）：
 *
 * - EV₁₀₀ = log₂(E × 100 / C)
 * - 换到 ISO S：EV_S = EV₁₀₀ + log₂(S / 100)
 * - 快门：t = N² / 2^EV_S（N 是光圈 f 值）
 *
 * 光圈和快门都按 1/3 档排：f 值是 2^(k/6)，快门是 2^(−k/3) 秒，显示时用相机上约定俗成的写法
 * （f/5.6 实际是 5.66，1/125 实际是 1/128）。计算用准确值，所以换算前后不会累积误差。
 */
internal object ExposureMath {

    /** ISO 选项。 */
    val ISO_OPTIONS = listOf(100, 200, 400, 800)

    /** f/1.4 到 f/22 的 1/3 档光圈，显示写法。第 i 项的准确值是 2^((i + 3) / 6)。 */
    val APERTURE_LABELS = listOf(
        "1.4", "1.6", "1.8", "2", "2.2", "2.5", "2.8", "3.2", "3.5", "4", "4.5", "5", "5.6",
        "6.3", "7.1", "8", "9", "10", "11", "13", "14", "16", "18", "20", "22",
    )

    /** 默认 f/2.8（和测光表的曝光换算一致）。 */
    val DEFAULT_APERTURE_INDEX = APERTURE_LABELS.indexOf("2.8")

    /** 第 [index] 档光圈的准确 f 值。 */
    fun aperture(index: Int): Double = 2.0.pow((index + 3) / 6.0)

    /** 30 s 到 1/8000 s 的 1/3 档快门写法，第 i 项对应 k = i − 15，时间 2^(−k/3) 秒。 */
    private val SHUTTER_LABELS = listOf(
        "30", "25", "20", "15", "13", "10", "8", "6", "5", "4", "3.2", "2.5", "2", "1.6", "1.3",
        "1", "0.8", "0.6", "0.5", "0.4",
        "1/3", "1/4", "1/5", "1/6", "1/8", "1/10", "1/13", "1/15", "1/20", "1/25", "1/30", "1/40", "1/50",
        "1/60", "1/80", "1/100", "1/125", "1/160", "1/200", "1/250", "1/320", "1/400", "1/500", "1/640",
        "1/800", "1/1000", "1/1250", "1/1600", "1/2000", "1/2500", "1/3200", "1/4000", "1/5000", "1/6400", "1/8000",
    )
    private const val SHUTTER_K_MIN = -15
    private val SHUTTER_K_MAX = SHUTTER_K_MIN + SHUTTER_LABELS.size - 1

    /** 设计稿给的有效 EV 范围（ISO 100）。超出时照样算，但提示不可靠。 */
    const val EV_MIN = -2.0
    const val EV_MAX = 18.0

    /**
     * ISO 100 下的曝光值；照度无效、或显示成「0 lx」时为 null。
     * 平滑后的照度在读数归零后会逼近 0，不能一边写「照度 0 lx」一边算出 EV −11、30 s 的快门。
     */
    fun ev100(lux: Float): Double? = LightMath.displayEv(lux)

    /** 给定 ISO 的曝光值。 */
    fun ev(ev100: Double, iso: Int): Double = ev100 + ln(iso / 100.0) / ln(2.0)

    /** 准确的快门时间（秒）。 */
    fun shutterSeconds(ev100: Double, iso: Int, apertureIndex: Int): Double {
        val n = aperture(apertureIndex)
        return n * n / 2.0.pow(ev(ev100, iso))
    }

    /** 最接近的标准快门档（按档数取最近，也就是对数尺度上最近）；超出 30 s–1/8000 s 时贴边并标出。 */
    fun nearestShutter(seconds: Double): StandardShutter? {
        if (!seconds.isFinite() || seconds <= 0.0) return null
        val k = (-3 * ln(seconds) / ln(2.0)).roundToInt()
        val range = when {
            k < SHUTTER_K_MIN -> ShutterRange.TOO_DARK
            k > SHUTTER_K_MAX -> ShutterRange.TOO_BRIGHT
            else -> ShutterRange.IN_RANGE
        }
        val kk = k.coerceIn(SHUTTER_K_MIN, SHUTTER_K_MAX)
        return StandardShutter(SHUTTER_LABELS[kk - SHUTTER_K_MIN], 2.0.pow(-kk / 3.0), range)
    }

    /** 照度、ISO、光圈 → 标准快门。照度无效时为 null。 */
    fun shutter(lux: Float, iso: Int, apertureIndex: Int): StandardShutter? {
        val ev = ev100(lux) ?: return null
        return nearestShutter(shutterSeconds(ev, iso, apertureIndex))
    }

    fun evInRange(ev100: Double): Boolean = ev100 in EV_MIN..EV_MAX
}
