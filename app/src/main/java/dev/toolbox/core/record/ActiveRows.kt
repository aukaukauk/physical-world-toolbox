package dev.toolbox.core.record

import java.util.RandomAccess

/**
 * 有多条录制、或新录制因时钟回拨排在旧记录之后时，沿用排好序的快照 [base]。
 * 变化只会发生在 [positions] 指定的几行；启动、停止、删行、改历史标题会换整份快照。
 * 不持有上一版的替换行，不会积累中间的录制进度。
 */
internal class ActiveRows<T> private constructor(
    val base: List<T>,
    private val positions: IntArray,
    private val changes: List<T>,
) : AbstractList<T>(), RandomAccess {

    override val size: Int get() = base.size

    override fun get(index: Int): T {
        if (index < positions.first() || index > positions.last()) return base[index]
        val offset = positions.binarySearch(index)
        return if (offset < 0) base[index] else changes[offset]
    }

    // 只有共享同一份底表和相同位置才允许跳过未变的行，普通 List 仍做结构比较。
    override fun equals(other: Any?): Boolean =
        if (other is ActiveRows<*> && other.base === base && other.positions === positions) {
            changes == other.changes
        } else super.equals(other)

    fun replace(next: T, match: (T) -> Boolean): ActiveRows<T>? {
        val slot = changes.indexOfFirst(match)
        if (slot < 0) return null
        val updated = ArrayList(changes)
        updated[slot] = next
        return ActiveRows(base, positions, updated)
    }

    fun difference(value: (T) -> Long): Long {
        var sum = 0L
        for (i in positions.indices) sum += value(changes[i]) - value(base[positions[i]])
        return sum
    }

    fun <R> mapChanges(rows: List<R>, render: (T) -> R): ActiveRows<R> =
        ActiveRows(rows, positions, changes.map(render))

    companion object {
        /** [base] 必须是只读快照。没有变化行时直接交给调用者走普通静态列表。 */
        fun <T> of(base: List<T>, changing: (T) -> Boolean): ActiveRows<T>? {
            val positions = base.indices.filter { changing(base[it]) }.toIntArray()
            if (positions.isEmpty()) return null
            return ActiveRows(base, positions, positions.map(base::get))
        }
    }
}
