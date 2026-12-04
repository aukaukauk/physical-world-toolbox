package dev.toolbox.feature.pitch

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 音名和音分的换算（十二平均律），以及读数的格式。纯函数，不碰 Android，有单元测试。
 *
 * 约定：MIDI 音高 69 是 A4，C4（中央 C）是 60；八度按科学音高记法，从 C 开始算（B3 之后是 C4）。
 * 参考音高 [referenceHz] 是 A4 的频率（440 或 442 Hz），只影响音名和音分，不影响测到的频率。
 */
object PitchMath {
    /** A4 的 MIDI 编号。 */
    const val A4_MIDI = 69

    /** 页面上能选的参考音高（A4，Hz）。 */
    val REFERENCE_OPTIONS_HZ: List<Int> = listOf(440, 442)

    /** 一个八度里的十二个音名，从 C 开始。升号用「♯」（U+266F）。 */
    private val NAMES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

    /** 频率 → 以 [referenceHz] 为 A4 的 MIDI 音高（带小数）；频率不是正的有限数时为 null。 */
    fun midiFloat(frequencyHz: Double, referenceHz: Double): Double? {
        if (!frequencyHz.isFinite() || frequencyHz <= 0.0 || !referenceHz.isFinite() || referenceHz <= 0.0) return null
        return A4_MIDI + 12.0 * log2(frequencyHz / referenceHz)
    }

    /** 最接近的音（MIDI 编号）。 */
    fun nearestMidi(frequencyHz: Double, referenceHz: Double): Int? = midiFloat(frequencyHz, referenceHz)?.roundToInt()

    /** 音 [midi] 的频率。 */
    fun noteFrequency(midi: Int, referenceHz: Double): Double = referenceHz * 2.0.pow((midi - A4_MIDI) / 12.0)

    /** [frequencyHz] 比音 [midi] 高多少音分（一个半音 = 100 音分），低为负。 */
    fun centsFrom(frequencyHz: Double, midi: Int, referenceHz: Double): Double =
        1200.0 * log2(frequencyHz / noteFrequency(midi, referenceHz))

    /** 音名（不带八度）：「A」「C♯」。 */
    fun noteName(midi: Int): String = NAMES[Math.floorMod(midi, 12)]

    /** 八度（科学音高记法）：C4 = 60 是 4，B3 = 59 是 3。 */
    fun octave(midi: Int): Int = floor(midi / 12.0).toInt() - 1

    /** 音名加八度：「A4」「C♯3」。八度为负时用「−」。 */
    fun noteLabel(midi: Int): String = noteName(midi) + formatSigned(octave(midi), plus = false)

    /** 八度的文字：「4」；负数用「−」。 */
    fun formatOctave(midi: Int): String = formatSigned(octave(midi), plus = false)

    /** 音分偏差：「+18」「−7」「0」。 */
    fun formatCents(cents: Int): String = formatSigned(cents, plus = true)

    /** 频率：1 kHz 以下一位小数（「440.0」），以上取整（「1318」）。 */
    fun formatHz(hz: Double): String =
        if (hz < 1000.0) String.format(Locale.ROOT, "%.1f", hz) else hz.roundToInt().toString()

    /** 显示频率的最后一位代表多少：1 kHz 以下 0.1 Hz，以上 1 Hz（和 [formatHz] 一致）。 */
    fun hzDisplayStep(hz: Double): Float = if (hz < 1000.0) 0.1f else 1f

    /** 清晰度（0..1）→「92%」。 */
    fun formatClarity(clarity: Float): String = "${(clarity * 100f).roundToInt().coerceIn(0, 100)}%"

    /** 参考音高的文字：「440」。 */
    fun formatReference(hz: Int): String = hz.toString()

    /** 音分偏差 → 偏差条上的位置 0..1（−50 在最左、+50 在最右，超出的贴边）。 */
    fun centsPosition(cents: Double): Float = ((cents + 50.0) / 100.0).toFloat().coerceIn(0f, 1f)

    private fun formatSigned(value: Int, plus: Boolean): String = when {
        value < 0 -> "−${abs(value)}"
        value > 0 && plus -> "+$value"
        else -> value.toString()
    }

    private fun log2(x: Double): Double = ln(x) / LN2

    private val LN2 = ln(2.0)
}
