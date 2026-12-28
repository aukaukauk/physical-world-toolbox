package dev.toolbox.feature.sound

/*
 * 声级计上跟着声音走的两样图形：电平条和频谱柱。新的读数每 20 ms 来一次，上一次还没走完就从画着的样子接着往新的走。
 * 这里只管「走到哪了」，走多快由界面给进度（0 到 1，已经过缓动）。纯计算，单元测试覆盖。
 */

/** 电平条。画出来只有「亮几段」这一个数，所以 [moveTo] 直接给它：没变就不用重画。 */
internal class LevelMotion(levelDb: Float) {
    private var from = levelDb
    private var to = levelDb
    private var shown = levelDb

    /** 现在亮几段。 */
    val lit: Int get() = SoundMath.litSegments(shown)

    /** 换一个目标，从画着的电平起步。 */
    fun aimAt(levelDb: Float) {
        from = shown
        to = levelDb
    }

    /** 走到 [progress]，返回亮几段。 */
    fun moveTo(progress: Float): Int {
        shown = from + (to - from) * progress
        return lit
    }
}

/** 一排频谱柱的高度（0 到 1），一起走。开始时都是 0。 */
internal class BarMotion(val size: Int) {
    private val from = FloatArray(size)
    private val to = FloatArray(size)
    private val shown = FloatArray(size)

    /** 第 [index] 根现在多高。 */
    operator fun get(index: Int): Float = shown[index]

    /** 换一组目标，从画着的样子起步；null 是没有频谱，都落到 0。[heights] 只读，不留着。 */
    fun aimAt(heights: FloatArray?) {
        shown.copyInto(from)
        for (i in 0 until size) to[i] = if (heights != null && i < heights.size) heights[i] else 0f
    }

    /** 走到 [progress]，返回有没有哪根动了。 */
    fun moveTo(progress: Float): Boolean {
        var moved = false
        for (i in 0 until size) {
            val next = from[i] + (to[i] - from[i]) * progress
            if (next != shown[i]) {
                shown[i] = next
                moved = true
            }
        }
        return moved
    }
}
