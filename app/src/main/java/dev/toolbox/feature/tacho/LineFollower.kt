package dev.toolbox.feature.tacho

import kotlin.math.abs

/**
 * 读数跟哪条谱线。两种方式：
 *
 * - 自动（默认）：分数最高的那条。上一次选的那条（[MATCH_RATIO] 以内）还在时，别的线要比它高出 [SWITCH_MARGIN_DB] 才换，
 *   免得分数差不多的两条线来回跳。
 * - 手动（用户点了一条，[select]）：每次在新的谱线里找离锁定频率最近、相对偏差不超过 [MATCH_RATIO] 的那条，
 *   找到就把锁定频率挪过去（转速慢慢变时跟得上）。一时找不到时仍给上一次找到的那条；连续 [LOST_UPDATES] 次找不到算丢了（[lost]），
 *   不再给读数，但不自动回到自动，等它回来或用户再选。分析中途断过（[interrupt]）之后，断之前找到的那条不再拿来顶。
 *
 * 纯逻辑，有状态、不是线程安全的。
 */
class LineFollower {
    /** 手动锁定的频率；自动时为 null。 */
    var lockedHz: Double? = null
        private set

    /** 手动锁定的谱线连续 [LOST_UPDATES] 次没找到。 */
    var lost: Boolean = false
        private set

    val manual: Boolean get() = lockedHz != null

    private var missed = 0
    private var lastMatch: SpectralLine? = null
    private var autoHz: Double? = null

    /** 用户点了一条谱线（[hz]），读数跟着它；null 回到自动。 */
    fun select(hz: Double?) {
        lockedHz = hz
        missed = 0
        lost = false
        lastMatch = null
    }

    /**
     * 分析断过（重新开始攒、麦克风断了、读数锁定着）：忘掉上一次找到的那条，没找到的次数从头数。
     * 断之前的读数可能是很久以前的，不能当成「一时没找到」接着显示。锁定的频率和 [lost] 不变。
     */
    fun interrupt() {
        missed = 0
        lastMatch = null
    }

    /** 收下一批谱线，返回读数跟的那条；没有时为 null。 */
    fun pick(lines: List<SpectralLine>): SpectralLine? {
        val locked = lockedHz
        if (locked != null) {
            val match = nearest(lines, locked)
            if (match != null) {
                lockedHz = match.frequencyHz
                missed = 0
                lost = false
                lastMatch = match
                return match
            }
            missed++
            if (missed >= LOST_UPDATES) {
                lost = true
                lastMatch = null
            }
            return lastMatch
        }
        val best = lines.maxByOrNull { it.score } ?: return null
        val previous = autoHz?.let { nearest(lines, it) }
        val chosen = if (previous != null && best.score - previous.score < SWITCH_MARGIN_DB) previous else best
        autoHz = chosen.frequencyHz
        return chosen
    }

    private fun nearest(lines: List<SpectralLine>, hz: Double): SpectralLine? =
        lines.filter { abs(it.frequencyHz - hz) <= MATCH_RATIO * hz }.minByOrNull { abs(it.frequencyHz - hz) }

    companion object {
        /** 新谱线和跟着的频率相对偏差在这以内算同一条。 */
        const val MATCH_RATIO = 0.03

        /** 手动锁定的谱线连续这么多次（每次 0.2 秒，共 3 秒）找不到就算丢了。 */
        const val LOST_UPDATES = 15

        /** 自动方式下换一条线要高出这么多分。 */
        const val SWITCH_MARGIN_DB = 3.0
    }
}
