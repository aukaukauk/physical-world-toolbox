package dev.toolbox.feature.soundgen

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * 主读数区里画的波形。都是示意图，不是实测：单音画三个周期，扫频越往右越密，噪声是一段固定的起伏
 * （白噪最碎，布朗噪最缓）。[x] 从左到右 0..1，结果 −1..1。纯函数，单元测试覆盖。
 */
enum class SoundPicture {
    SINE, SQUARE, TRIANGLE, SAWTOOTH, SWEEP_LOG, SWEEP_LINEAR, WHITE, PINK, BROWN;

    /** @param shift 图往左走了多少，0..[SHIFT_CYCLE] 一轮，首尾接得上；扫频不走。 */
    fun level(x: Double, shift: Double): Double = when (this) {
        SINE -> ToneMath.shape(Waveform.SINE, x * PERIODS + shift)
        SQUARE -> ToneMath.shape(Waveform.SQUARE, x * PERIODS + shift)
        TRIANGLE -> ToneMath.shape(Waveform.TRIANGLE, x * PERIODS + shift)
        SAWTOOTH -> ToneMath.shape(Waveform.SAWTOOTH, x * PERIODS + shift)
        // 相位是频率对位置的积分：对数扫频的频率按倍数长，线性的匀速长
        SWEEP_LOG -> sin(2 * PI * SWEEP_CYCLES * (SWEEP_RATIO.pow(x) - 1) / (SWEEP_RATIO - 1))
        SWEEP_LINEAR -> sin(2 * PI * SWEEP_CYCLES * x * (LINEAR_START + (1 - LINEAR_START) * x))
        WHITE -> at(WHITE_POINTS, x, shift)
        PINK -> at(PINK_POINTS, x, shift)
        BROWN -> at(BROWN_POINTS, x, shift)
    }

    companion object {
        /** 走这么多个周期算一轮：单音每走 1 就重复，噪声走满一轮才重复。 */
        const val SHIFT_CYCLE = 6

        private const val PERIODS = 3
        private const val SWEEP_CYCLES = 11.0
        private const val SWEEP_RATIO = 12.0
        private const val LINEAR_START = 0.08

        /** 一屏宽里有多少个折点。 */
        private const val POINTS_PER_WIDTH = 75
        private const val POINTS = POINTS_PER_WIDTH / PERIODS * SHIFT_CYCLE

        /** 挑过的种子：循环走到哪，画出来的一段都上下撑得开。 */
        private const val SEED = 1812L

        private val WHITE_POINTS = points { it }
        private val PINK_POINTS = PinkFilter().let { f -> points { f.next(it) } }
        private val BROWN_POINTS = BrownFilter(0.93).let { f -> points { f.next(it) } }

        /** 用真的滤波器滤一段随机数，去掉首尾的高低差（要接成一圈），再拉到最低 −1、最高 1。 */
        private fun points(filter: (Float) -> Float): DoubleArray {
            val random = XorShift(SEED)
            repeat(200) { filter(random.nextUniform()) }
            val raw = DoubleArray(POINTS + 1) { filter(random.nextUniform()).toDouble() }
            val drift = (raw[POINTS] - raw[0]) / POINTS
            val level = DoubleArray(POINTS) { raw[it] - drift * it }
            val low = level.min()
            val high = level.max()
            return DoubleArray(POINTS) { 2 * (level[it] - low) / (high - low) - 1 }
        }

        private fun at(points: DoubleArray, x: Double, shift: Double): Double {
            val p = x * POINTS_PER_WIDTH + shift * (POINTS_PER_WIDTH / PERIODS)
            val i = floor(p).toInt()
            val t = p - i
            return points[Math.floorMod(i, POINTS)] * (1 - t) + points[Math.floorMod(i + 1, POINTS)] * t
        }

        fun of(settings: SoundSettings): SoundPicture = when (settings.mode) {
            SoundMode.TONE -> when (settings.waveform) {
                Waveform.SINE -> SINE
                Waveform.SQUARE -> SQUARE
                Waveform.TRIANGLE -> TRIANGLE
                Waveform.SAWTOOTH -> SAWTOOTH
            }
            SoundMode.SWEEP -> if (settings.sweep.mode == SweepMode.LOG) SWEEP_LOG else SWEEP_LINEAR
            SoundMode.NOISE -> when (settings.noise) {
                NoiseKind.WHITE -> WHITE
                NoiseKind.PINK -> PINK
                NoiseKind.BROWN -> BROWN
            }
        }
    }
}
