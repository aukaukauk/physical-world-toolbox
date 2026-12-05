package dev.toolbox.feature.doppler

import dev.toolbox.feature.sonar.SonarMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/**
 * 多普勒测速的常量、换算和格式化。纯函数，单元测试覆盖（`DopplerMathTest`）。
 *
 * 信号链：麦克风采样 → [CarrierBaseband]（以载波为中心下变频、抽取 [DECIMATION] 倍）→ [DopplerAnalyzer]（[SPECTRUM_SIZE]
 * 点基带谱，每 [HOP] 个基带采样一帧）→ [ListenTracker]（找峰、校零、换算成速度）。真机上要调的门限都在这里和
 * [ListenTracker] 的 companion 里。
 */
object DopplerMath {

    /** 三档载波（Hz）：6 kHz 一定放得出、听得到；18、20 kHz 多数成年人听不见，但要看机型。 */
    val CARRIERS_HZ = doubleArrayOf(6_000.0, 18_000.0, 20_000.0)

    /** 默认 18 kHz。 */
    const val DEFAULT_CARRIER = 1

    /** 18 kHz 及以上算近超声：说明里多提一句「有些手机放不出或听不到」。 */
    const val NEAR_ULTRASOUND_HZ = 18_000.0

    /** 声速：固定按 20 °C 算。气温差 10 °C 速度差 1.8%，比室内反射带来的抖动小。 */
    val SPEED_OF_SOUND: Double = SonarMath.speedOfSound(20.0)

    /** 下变频后每多少个输入采样出一个基带采样。48 kHz 时基带率 1500 Hz。 */
    const val DECIMATION = 32

    /** 下变频低通（归一化 Hann 窗）的长度，覆盖相邻两个抽取点。 */
    const val BASEBAND_TAPS = 64

    /** 基带谱的点数：48 kHz 时 170.7 ms 的窗、5.86 Hz 一格。 */
    const val SPECTRUM_SIZE = 256

    /** 每来多少个新的基带采样出一帧谱：48 kHz 时 21.3 ms，约 47 帧 / 秒。 */
    const val HOP = 32

    /** 发声电平的默认值（dB）：近超声要响一点才传得远。 */
    const val DEFAULT_LEVEL_DB = -6

    /** 载波下标是不是近超声档（18、20 kHz）。 */
    fun isNearUltrasound(carrierIndex: Int): Boolean = carrierHz(carrierIndex) >= NEAR_ULTRASOUND_HZ

    /** 载波下标 → 频率；越界时取默认档。 */
    fun carrierHz(index: Int): Double = CARRIERS_HZ.getOrElse(index) { CARRIERS_HZ[DEFAULT_CARRIER] }

    /** 基带采样率。 */
    fun basebandRate(sampleRate: Int): Double = sampleRate.toDouble() / DECIMATION

    /** 基带谱一格的宽度（Hz）。 */
    fun binHz(sampleRate: Int): Double = basebandRate(sampleRate) / SPECTRUM_SIZE

    /**
     * 频移 [shiftHz] 对应的径向速度（m/s），正数是靠近。[referenceHz] 是静止时听到的频率。
     * 按听的一方在动算：f' = f·(1 + v / c)。[reflected] 为真时声音走一个来回，频移加倍，速度再除以 2。
     */
    fun velocity(shiftHz: Double, referenceHz: Double, reflected: Boolean = false): Double {
        val v = SPEED_OF_SOUND * shiftHz / referenceHz
        return if (reflected) v / 2 else v
    }

    /** 带符号的速度，两位小数：「+0.42」「−1.30」；四舍五入为 0 时是「0.00」，不带符号。null 原样返回。 */
    fun formatSpeed(metersPerSecond: Double?): String? = metersPerSecond?.takeIf { it.isFinite() }?.let { signed(it, 2) }

    /** 读数卡里的速度：带符号、带单位，「+1.23 m/s」。 */
    fun formatSpeedWithUnit(metersPerSecond: Double?): String? = formatSpeed(metersPerSecond)?.let { "$it m/s" }

    /** 频移，一位小数、带符号：「+52.4」。 */
    fun formatShift(hz: Double?): String? = hz?.takeIf { it.isFinite() }?.let { signed(it, 1) }

    /** 幅度（满幅为 1）→ 「−31 dBFS」；没有或为 0 时 null。 */
    fun formatDbfs(amplitude: Double?): String? {
        if (amplitude == null || !amplitude.isFinite() || amplitude <= 0.0) return null
        val db = Math.round(20 * log10(amplitude)).toInt()
        val text = if (db < 0) "−${-db}" else "$db"
        return "$text dBFS"
    }

    /** 当声源时主读数的千赫数：「18」「6」。 */
    fun formatKhz(hz: Double): String {
        val khz = hz / 1000
        return if (khz == Math.rint(khz)) khz.toLong().toString() else String.format(Locale.ROOT, "%.1f", khz)
    }

    private fun signed(value: Double, decimals: Int): String {
        val text = String.format(Locale.ROOT, "%.${decimals}f", abs(value))
        val zero = text.all { it == '0' || it == '.' }
        return when {
            zero -> text
            value < 0 -> "−$text"
            else -> "+$text"
        }
    }
}
