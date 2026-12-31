package dev.toolbox.feature.spectrum

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.tr
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 频谱分析仪录什么：不逐帧录整条频谱，每 [ROW_SECONDS] 秒一行摘要（每秒约 20 行）。
 *
 * 每一行是这段时间里各帧**原始**功率谱（没有经过页面上「实时 / 平均 / 峰值保持」的平滑）的平均，
 * 和页面的显示方式、频率轴、平均方式都无关，所以录制中这些设置照常可以切换，不会改变录下的数据的含义。
 * FFT 点数（[SpectrumMath.FFT_SIZE]）和窗函数（Hann）在这一页是固定的，不是设置。
 *
 * 电平和页面一样按音源的标称灵敏度加声级计页的校准偏移换算成近似声压级（dB，不计权）；
 * 换算用的偏移也录成一列，减掉它就是 dBFS。
 */
internal object SpectrumRecording {
    /** 数据源：麦克风。 */
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.MICROPHONE).encode()

    /** 每行多长时间（秒）。20 ms 一帧时平均每 2.5 帧一行。 */
    const val ROW_SECONDS = 0.05

    /** 总电平从这个频率算起（和峰值的下限、对数轴的起点一致）。 */
    const val TOTAL_LOW_HZ = SpectrumMath.MIN_PEAK_HZ

    /** 倍频程的中心频率：1 kHz · 2^k，k = −5..4（标称 31.5 Hz … 16 kHz）。 */
    val OCTAVE_CENTERS_HZ: FloatArray = FloatArray(10) { (1000.0 * 2.0.pow(it - 5)).toFloat() }

    private val OCTAVE_NAMES = listOf("31.5 Hz", "63 Hz", "125 Hz", "250 Hz", "500 Hz", "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz")
    private val OCTAVE_KEYS = listOf("31_5", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

    /** 倍频程的边界：中心 · 2^(±1/2)，相邻两带共用一个边界，11 个。 */
    val OCTAVE_EDGES_HZ: FloatArray = FloatArray(OCTAVE_CENTERS_HZ.size + 1) {
        (1000.0 * 2.0.pow(it - 5.5)).toFloat()
    }

    private val LEVEL: String get() = tr("近似声压级，不计权", "approximate SPL, unweighted")

    const val PEAK_HZ = 0
    const val PEAK_DB = 1
    const val TOTAL_DB = 2
    const val FIRST_OCTAVE = 3
    val OFFSET_DB: Int = FIRST_OCTAVE + OCTAVE_CENTERS_HZ.size
    val CLIPPED: Int = OFFSET_DB + 1

    val COLUMNS: List<RecordColumn> get() = buildList {
        add(RecordColumn("peak_hz", tr("峰值频率（20 Hz 以上最强的频率）", "Peak frequency (strongest above 20 Hz)"), "Hz"))
        add(RecordColumn("peak_db", tr("峰值电平（$LEVEL）", "Peak level ($LEVEL)"), "dB"))
        add(RecordColumn("total_db", tr("总电平，20 Hz 以上（$LEVEL）", "Total level above 20 Hz ($LEVEL)"), "dB"))
        OCTAVE_NAMES.forEachIndexed { i, name ->
            add(RecordColumn("oct_${OCTAVE_KEYS[i]}", tr("倍频程 $name（$LEVEL）", "Octave $name ($LEVEL)"), "dB"))
        }
        add(RecordColumn("offset_db", tr("换算偏移（音源标称灵敏度 + 校准，电平减去它即 dBFS）", "Conversion offset (nominal source sensitivity + calibration; level minus this is dBFS)"), "dB"))
        add(RecordColumn("clipped", tr("削波（1 = 这一行里有采样接近满幅）", "Clipping (1 = a sample in this row is near full scale)"), null))
    }
}

/**
 * 把逐帧的原始功率谱攒成 [SpectrumRecording] 的一行。不是线程安全的，只在分析线程上用。
 *
 * 按收到的采样数计时：攒够 [SpectrumRecording.ROW_SECONDS] 秒的采样就出一行，多出来的采样算进下一行，
 * 所以长期平均正好每秒 20 行。这段时间里一帧有效的频谱都没有（静音、刚开始攒 FFT 窗口）时，
 * 峰值和各电平留空（NaN），换算偏移和削波照常写。
 */
internal class SpectrumRecordRows {
    /** 最近出的一行，按 [SpectrumRecording.COLUMNS] 的顺序；[add] 返回 true 之后读。会被下一行改写。 */
    val row = DoubleArray(SpectrumRecording.COLUMNS.size)

    private var power = DoubleArray(0)
    private var validFrames = 0
    private var samples = 0L
    private var clipped = false
    private var sampleRate = 0
    private val octaves = DoubleArray(SpectrumRecording.OCTAVE_CENTERS_HZ.size)

    /** 丢掉攒了一半的行（重新开始录制时）。 */
    fun reset() {
        power.fill(0.0)
        validFrames = 0
        samples = 0L
        clipped = false
    }

    /**
     * 计入一帧。
     *
     * @param framePower 这一帧的原始单边功率谱（[SpectrumAnalyzer.lastFramePower]）；这一帧没有频谱时为 null。
     * @param offsetDb dBFS → dB 的偏移（音源的标称灵敏度加用户校准）。
     * @param frameClipped 这一帧里有没有采样接近满幅。
     * @return 攒够了一行：结果在 [row] 里。
     */
    fun add(
        framePower: DoubleArray?,
        frameSamples: Int,
        sampleRateHz: Int,
        binHz: Float,
        offsetDb: Float,
        frameClipped: Boolean,
    ): Boolean {
        if (frameSamples <= 0 || sampleRateHz <= 0) return false
        if (sampleRateHz != sampleRate) {
            sampleRate = sampleRateHz
            reset()
        }
        if (framePower != null) {
            if (power.size != framePower.size) {
                power = DoubleArray(framePower.size)
                validFrames = 0
            }
            for (k in framePower.indices) power[k] += framePower[k]
            validFrames++
        }
        clipped = clipped || frameClipped
        samples += frameSamples
        val perRow = max(1L, (SpectrumRecording.ROW_SECONDS * sampleRateHz).roundToLong())
        if (samples < perRow) return false
        // 一帧特别长（超过两行）时不连出几行一样的：多出来的整行丢掉
        samples %= perRow
        fill(binHz, sampleRateHz / 2f, offsetDb)
        power.fill(0.0)
        validFrames = 0
        clipped = false
        return true
    }

    private fun fill(binHz: Float, nyquistHz: Float, offsetDb: Float) {
        row[SpectrumRecording.OFFSET_DB] = offsetDb.toDouble()
        row[SpectrumRecording.CLIPPED] = if (clipped) 1.0 else 0.0
        val count = SpectrumRecording.OCTAVE_CENTERS_HZ.size
        if (validFrames == 0 || binHz <= 0f) {
            row[SpectrumRecording.PEAK_HZ] = Double.NaN
            row[SpectrumRecording.PEAK_DB] = Double.NaN
            row[SpectrumRecording.TOTAL_DB] = Double.NaN
            for (i in 0 until count) row[SpectrumRecording.FIRST_OCTAVE + i] = Double.NaN
            return
        }
        val n = validFrames.toDouble()
        for (k in power.indices) power[k] /= n

        val peak = SpectrumMath.findPeak(power, binHz)
        row[SpectrumRecording.PEAK_HZ] = peak?.frequencyHz?.toDouble() ?: Double.NaN
        row[SpectrumRecording.PEAK_DB] = peak?.let { SpectrumMath.levelDb(it.meanSquare, offsetDb).toDouble() } ?: Double.NaN

        var total = 0.0
        for (k in max(1, ceil(SpectrumRecording.TOTAL_LOW_HZ / binHz).toInt()) until power.size) total += power[k]
        row[SpectrumRecording.TOTAL_DB] = SpectrumMath.levelDb(total, offsetDb).toDouble()

        SoundMath.aggregateBands(power, binHz, SpectrumRecording.OCTAVE_EDGES_HZ, octaves)
        for (i in 0 until count) {
            // 整个频带都在采样率一半以上：没有数据（最高一带在 44.1 kHz 采样时只到约 22 kHz，照常算）
            val below = SpectrumRecording.OCTAVE_EDGES_HZ[i] < nyquistHz
            row[SpectrumRecording.FIRST_OCTAVE + i] =
                if (below) SpectrumMath.levelDb(octaves[i], offsetDb).toDouble() else Double.NaN
        }
    }
}
