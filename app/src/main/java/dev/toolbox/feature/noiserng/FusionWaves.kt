package dev.toolbox.feature.noiserng

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** 一格此刻的样子：哪一位、翻到一半时有多宽、写进去了几成、有波经过时缩进去多少。 */
internal class CellLook {
    var bit = false
    var width = 1f
    var written = 0f
    var dip = 0f

    fun set(bit: Boolean, width: Float = 1f, written: Float = 1f, dip: Float = 0f) {
        this.bit = bit
        this.width = width
        this.written = written
        this.dip = dip
    }

    /** 从 [from] 翻到 [to]，相同就不翻，只缩一下。 */
    fun turn(from: Boolean, to: Boolean, progress: Float) {
        val f = progress.coerceIn(0f, 1f)
        set(if (f < 0.5f) from else to, if (from == to) 1f else flipWidth(f), dip = sin(PI.toFloat() * f))
    }

    /** 翻成结果：亮的格子是 1，其余的像没写过。 */
    fun show(lit: Boolean, progress: Float) {
        val f = progress.coerceIn(0f, 1f)
        width = flipWidth(f)
        if (f < 0.5f) return
        bit = lit
        written = if (lit) 1f else 0f
    }
}

/**
 * 压缩那一段：两侧同样高的源两排一起倒进来，从上到下四道波，从两边往中间走，波到哪一格，哪一格就按这几个源改没改它来翻。
 *
 * 每格翻不翻都是真的。异或不分先后，所以前一道波还没走完、后一道就进来，最后也正好是哈希。
 * 纯函数，单元测试覆盖。进度都是这一段的 0 到 1。
 */
internal class FusionWaves(trace: FusionTrace) {
    private val flips = Array(WAVES) { w ->
        BooleanArray(ToeplitzHash.OUT_BITS) { k ->
            sourcesOf(w).count { trace.stages[it][k] != trace.stages[it + 1][k] } % 2 == 1
        }
    }

    /** 第 [k] 格在 [progress] 时的样子，写进 [look]。 */
    fun read(k: Int, progress: Float, look: CellLook) {
        var bit = false
        var width = 1f
        var dip = 0f
        for (w in 0 until WAVES) {
            val f = arrival(w, k, progress)
            if (f <= 0f) break
            dip = maxOf(dip, if (f < 1f) sin(PI.toFloat() * f) else 0f)
            if (!flips[w][k]) continue
            if (f < 1f) width *= flipWidth(f)
            if (f >= 0.5f) bit = !bit
        }
        look.set(bit, width, written = arrival(0, k, progress), dip = dip)
    }

    companion object {
        private const val WAVES = 4
        private const val ROWS = FusionGeometry.ROWS
        private const val SIDE = 16

        /** 两道波隔多久、一道波走多久、一格翻多久；加起来正好走完这一段。一格翻完，下一道波才到。 */
        private const val STAGGER = 0.2f
        private const val TRAVEL = 0.24f
        private const val TURN = 0.16f

        private fun rowsOf(wave: Int) = (2 * wave..2 * wave + 1).filter { it < ROWS }

        private fun sourcesOf(wave: Int) = rowsOf(wave).flatMap { listOf(it, it + ROWS) }.filter { it < NoiseSource.entries.size }

        /** 每道波多久到每一格，0..1：离它从哪一侧、哪一排进来有多远。 */
        private val DELAYS = Array(WAVES) { w ->
            val y = (rowsOf(w).average().toFloat() + 0.5f) * SIDE / ROWS
            // 最后一排的右边是系统随机数，还没轮到它
            val both = sourcesOf(w).any { it >= ROWS }
            FloatArray(ToeplitzHash.OUT_BITS) { k ->
                val col = k % SIDE
                val across = if (both) minOf(col, SIDE - 1 - col) else col
                (hypot(across.toFloat(), (k / SIDE + 0.5f - y) * 0.8f) / 19f).coerceIn(0f, 1f)
            }
        }

        private fun arrival(wave: Int, k: Int, progress: Float): Float =
            ((progress - wave * STAGGER - DELAYS[wave][k] * TRAVEL) / TURN).coerceIn(0f, 1f)

        /** 压缩时第 [lane] 个源是不是正在倒。 */
        fun pouring(lane: Int, progress: Float): Boolean =
            lane < NoiseSource.entries.size && lane % ROWS / 2 == floor(progress / STAGGER).toInt().coerceIn(0, WAVES - 1)
    }
}

private fun flipWidth(progress: Float): Float = abs(cos(PI.toFloat() * progress))
