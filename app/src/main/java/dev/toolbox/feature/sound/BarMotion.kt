package dev.toolbox.feature.sound

import kotlin.math.abs

/*
 * 声级计上跟着声音走的两样图形：电平条和频谱柱。新的读数每 20 ms 来一次，每一拍往最新的读数靠近一截（见 `glide`）。
 * 这里只管「走到哪了」，每一拍走几成由界面给。纯计算，单元测试覆盖。
 */

/** 电平条。画出来只有「亮几段」这一个数：没变就不用重画。 */
internal class LevelMotion(levelDb: Float) {
    private var shown = levelDb

    /** 现在亮几段。 */
    val lit: Int get() = SoundMath.litSegments(shown)

    /** 往 [levelDb] 靠近 [share] 成，返回是不是还没到。 */
    fun approach(levelDb: Float, share: Float): Boolean {
        shown += (levelDb - shown) * share
        if (abs(levelDb - shown) >= NEAR_DB) return true
        shown = levelDb
        return false
    }

    private companion object {
        /** 一段有好几分贝宽，差这么点看不出来。 */
        const val NEAR_DB = 0.05f
    }
}

/** 一排频谱柱的高度（0 到 1），一起走。开始时都是 0。 */
internal class BarMotion(val size: Int) {
    private val shown = FloatArray(size)

    /** 有柱子动了就加一：没变就不用重画。 */
    var moves = 0
        private set

    /** 第 [index] 根现在多高。 */
    operator fun get(index: Int): Float = shown[index]

    /** 往 [heights] 靠近 [share] 成，返回是不是还有没到的；null 是没有频谱，都落到 0。[heights] 只读，不留着。 */
    fun approach(heights: FloatArray?, share: Float): Boolean {
        var moved = false
        var away = false
        for (i in 0 until size) {
            val target = if (heights != null && i < heights.size) heights[i] else 0f
            val next = shown[i] + (target - shown[i]) * share
            val near = abs(target - next) < NEAR
            if (!near) away = true
            // 差一点点就算到了；原地没动时不算
            val at = if (near) target else next
            if (at != shown[i]) {
                shown[i] = at
                moved = true
            }
        }
        if (moved) moves++
        return away
    }

    private companion object {
        /** 柱子 120 dp 高，差千分之一不到半个像素。 */
        const val NEAR = 0.001f
    }
}
