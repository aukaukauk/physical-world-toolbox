package dev.toolbox.feature.pitch

/**
 * 最近一段数据从小到大排好的样子：进来一个、出去一个都只挪中间那一截，取中位数、百分位时不用把整段重新排一遍。
 *
 * 只记值，不记先后：该拿掉哪一个由调用方说（它自己有环形缓冲）。不收 NaN。
 *
 * @param capacity 最多同时放多少个。
 */
internal class SortedWindow(capacity: Int) {
    /** 前 [size] 个有效，从小到大；后面的是用剩下的，别读。 */
    val values = DoubleArray(capacity)

    var size = 0
        private set

    fun add(value: Double) {
        val at = position(value)
        values.copyInto(values, at + 1, at, size)
        values[at] = value
        size++
    }

    /** 拿掉一个和 [value] 相等的；它一定要在里面。 */
    fun remove(value: Double) {
        val at = position(value)
        values.copyInto(values, at, at + 1, size)
        size--
    }

    fun clear() {
        size = 0
    }

    /** [value] 所在的位置（有几个相等的，哪个都行）；不在里面时是它该插进去的位置。 */
    private fun position(value: Double): Int {
        val found = values.binarySearch(value, 0, size)
        return if (found >= 0) found else -found - 1
    }
}
