package dev.toolbox.feature.soundgen

import java.util.Locale
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** 波形。顺序即页面上选项组的顺序。 */
enum class Waveform { SINE, SQUARE, TRIANGLE, SAWTOOTH }

/** 最接近的十二平均律音：[name] 如「A」「C#」，[octave] 按科学音高记号（中央 C 是 C4），[cents] 是偏离它的音分（−50..50）。 */
data class NoteName(val name: String, val octave: Int, val cents: Int) {
    val label: String get() = "$name$octave"
}

/** 单音的纯计算：音名、格式化、波形。单元测试覆盖。 */
object ToneMath {
    const val MIN_HZ = 20.0
    const val MAX_HZ = 20_000.0
    const val A4_HZ = 440.0
    const val DEFAULT_HZ = A4_HZ

    /** 音名刻度两头的音（相对 A4 的半音数）：范围里最低、最高的整半音。 */
    const val LOWEST_NOTE = -53
    const val HIGHEST_NOTE = 66

    private val NAMES = arrayOf("A", "A#", "B", "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#")

    /** 相对 A4 的半音数（可以是小数）。 */
    fun semitones(hz: Double): Double = 12.0 * ln(hz / A4_HZ) / ln(2.0)

    /** 相对 A4 第 [n] 个半音的频率。 */
    fun noteHz(n: Int): Double = A4_HZ * 2.0.pow(n / 12.0)

    /** 最接近的音和偏离的音分；非有限或非正数为 null。 */
    fun nearestNote(hz: Double): NoteName? {
        if (!hz.isFinite() || hz <= 0) return null
        val s = semitones(hz)
        val n = s.roundToInt()
        return NoteName(noteName(n), octave(n), ((s - n) * 100).roundToInt())
    }

    /** 相对 A4 第 [n] 个半音的音名，不带八度。 */
    fun noteName(n: Int): String = NAMES[Math.floorMod(n, 12)]

    /** 相对 A4 第 [n] 个半音在第几个八度（中央 C 是 C4）。 */
    fun octave(n: Int): Int = 4 + Math.floorDiv(n + 9, 12)

    fun clamp(hz: Double): Double = if (hz.isNaN()) DEFAULT_HZ else hz.coerceIn(MIN_HZ, MAX_HZ)

    /**
     * 键入的频率：是数字就收，按 0.1 Hz 取整，超出范围的夹到 [MIN_HZ]..[MAX_HZ]（在读数上直接改，没有「确定」可以置灰）；
     * 不是数字（空着、只有一个小数点）为 null，页面当作没改。
     */
    fun parseHz(text: String): Double? {
        val v = text.trim().toDoubleOrNull() ?: return null
        if (!v.isFinite()) return null
        return ((v * 10).roundToLong() / 10.0).coerceIn(MIN_HZ, MAX_HZ)
    }

    /** 「440.0」：一位小数。 */
    fun formatHz(hz: Double): String = String.format(Locale.ROOT, "%.1f", hz)

    /**
     * 不限带宽的理想波形，[phase] 是 0..1 的周期位置，幅度 ±1。都从 0 往上走，和正弦同相。
     * 页面上画示意图用；真正发声的 [ToneGenerator] 在方波和锯齿的跳变处另做抗混叠。
     */
    fun shape(waveform: Waveform, phase: Double): Double {
        val p = phase - floor(phase)
        return when (waveform) {
            Waveform.SINE -> sin(2 * PI * p)
            Waveform.SQUARE -> if (p < 0.5) 1.0 else -1.0
            Waveform.TRIANGLE -> when {
                p < 0.25 -> 4 * p
                p < 0.75 -> 2 - 4 * p
                else -> 4 * p - 4
            }
            Waveform.SAWTOOTH -> {
                val q = p + 0.5
                2 * (q - floor(q)) - 1
            }
        }
    }

    /**
     * PolyBLEP：在跳变点前后各一个采样里把理想阶跃换成平滑的多项式，压住方波、锯齿在高频时的混叠。
     * [t] 是 0..1 的周期位置（跳变在 0 处），[dt] 是每个采样走过的周期（频率 / 采样率）。
     */
    fun polyBlep(t: Double, dt: Double): Double = when {
        dt <= 0 -> 0.0
        t < dt -> {
            val x = t / dt
            x + x - x * x - 1
        }
        t > 1 - dt -> {
            val x = (t - 1) / dt
            x * x + x + x + 1
        }
        else -> 0.0
    }
}
