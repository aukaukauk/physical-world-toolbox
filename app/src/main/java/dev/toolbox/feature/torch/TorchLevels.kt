package dev.toolbox.feature.torch

import kotlin.math.abs

/**
 * 手电的亮度分段：设备的亮度档（1..maxLevel，有的机型有 100 档）并成至多 [MAX_SEGMENTS] 段，点哪段就到哪段。
 *
 * 第 s 段（从 1 数，共 n 段）对应设备档 ⌈maxLevel × s / n⌉：最高一段就是设备最大档，各段之间按档位均匀分开，
 * 最低一段是最大档的五分之一左右（100 档时是第 20 档），不会暗到看不见。设备不到 5 档时每档一段；
 * 只能开关的设备（maxLevel = 1）只有一段，页面不显示亮度条。
 */
internal object TorchLevels {

    const val MAX_SEGMENTS = 5

    /** 段数：设备档数和 [MAX_SEGMENTS] 取小的；只能开关时为 1。 */
    fun segmentCount(maxLevel: Int): Int = maxLevel.coerceIn(1, MAX_SEGMENTS)

    /** 第 [segment] 段（从 1 数，超出范围时夹到两头）对应的设备亮度档。 */
    fun levelOf(segment: Int, maxLevel: Int): Int {
        val max = maxLevel.coerceAtLeast(1)
        val n = segmentCount(max)
        val s = segment.coerceIn(1, n)
        // 向上取整：段数不超过档数，相邻两段至少差一档，最高一段正好是最大档
        return ((max.toLong() * s + n - 1) / n).toInt()
    }

    /** 离设备档 [level] 最近的一段，一样近时取亮的那段。进页面时按系统的默认亮度选起始段。 */
    fun segmentFor(level: Int, maxLevel: Int): Int =
        (1..segmentCount(maxLevel)).minWith(compareBy<Int> { abs(levelOf(it, maxLevel) - level) }.thenByDescending { it })
}
