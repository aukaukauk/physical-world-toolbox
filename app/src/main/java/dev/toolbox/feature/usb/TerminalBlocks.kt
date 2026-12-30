package dev.toolbox.feature.usb

/**
 * 末尾不断插入行时，如果一行占一个懒列表项，每帧所有可见行的列表下标都会变。
 * 把相邻的行固定成小组。组内每行仍单独排版，折行、字号、颜色和无障碍文字都按原行处理。
 *
 * [groups] 由旧到新。跟随到最底下时按行号固定分组，通常只会改动两端。
 * 手动翻阅时，绝不往上一帧已有的组里追加新行，避免把用户正在读的那一行挤走。
 */
internal class TerminalBlocks private constructor(
    private val groups: Groups,
    private val source: Any?,
    private val compact: Boolean,
) {
    constructor() : this(Groups(0), null, false)

    internal class Group(val key: Long, val lines: List<TerminalLine>) {
        // 最新一遍排版的实际像素高度。中英文混排和放大时一条消息可能占多行。
        val heights = IntArray(lines.size)
        // 同一份分组只量一次。发送和提示不影响接收字号。
        val longest = run {
            var n = 0
            for (i in lines.indices) {
                val line = lines[i]
                if (line.kind == LineKind.RX) n = maxOf(n, line.columns)
            }
            n
        }

        fun same(input: List<TerminalLine>, start: Int, end: Int): Boolean =
            lines.size == end - start && lines.indices.all { lines[it] === input[start + it] }
    }

    /** 只在构建下一帧的过程中填入，提交后不再改动。回看时最多会累积五百个单行组。 */
    private class Groups(capacity: Int) : AbstractList<Group>(), RandomAccess {
        private var entries = arrayOfNulls<Group>(capacity)
        override var size = 0
            private set
        private var widest = -1
        val longest: Int get() = if (widest >= 0) get(widest).longest else 0

        override fun get(index: Int): Group {
            if (index !in indices) throw IndexOutOfBoundsException()
            return entries[index]!!
        }

        private fun reserve(end: Int) {
            if (end > entries.size) entries = entries.copyOf(maxOf(end, entries.size * 2))
        }

        fun add(group: Group) {
            reserve(size + 1)
            if (group.longest > longest) widest = size
            entries[size++] = group
        }

        /** 复制中间的整组，末组可能仍在编辑。最宽组没被淘汰就不再遍历这些行。 */
        fun copyMiddle(old: Groups, first: Int) {
            val end = size + old.lastIndex - first
            reserve(end)
            old.entries.copyInto(entries, size, first, old.lastIndex)
            val start = size
            size = end
            if (old.longest <= longest) return
            if (old.widest in first until old.lastIndex) {
                widest = start + old.widest - first
            } else {
                for (i in end - 1 downTo start) {
                    if (get(i).longest > longest) widest = i
                    if (longest == old.longest) break
                }
            }
        }
    }

    val reversed = groups.asReversed()
    val longest: Int get() = groups.longest

    fun next(lines: List<TerminalLine>, pinned: Boolean, anchor: Long? = null): TerminalBlocks {
        // 行号连续的同源快照才允许按行号差定位。普通 List 仍逐项核对。
        val origin = (lines as? TerminalHistory.Rows)?.takeIf {
            it.last().id - it.first().id == it.lastIndex.toLong()
        }?.source
        val regular = (lines.size + GROUP_SIZE - 1) / GROUP_SIZE + 1
        val updated = Groups(if (pinned) regular else maxOf(regular, groups.size + 1))
        // 同一终端只会改写末行和淘汰开头。缩放要拆组，回到底部要恢复固定分组，
        // 其余时间一旦对上起点，就能整段沿用中间各组，绝不保留旧的整份快照。
        val reuse = origin != null && source === origin && anchor == null && (!pinned || compact) &&
            groups.isNotEmpty() && lines.last().id >= groups.last().lines.last().id
        var cursor = 0
        var start = 0
        while (start < lines.size) {
            val id = lines[start].id
            while (cursor < groups.size && groups[cursor].lines.last().id < id) cursor++
            if (reuse && cursor < groups.lastIndex && groups[cursor].lines.first() === lines[start]) {
                updated.copyMiddle(groups, cursor)
                cursor = groups.lastIndex
                start = (groups[cursor].lines.first().id - lines.first().id).toInt()
                continue
            }
            val old = groups.getOrNull(cursor)?.takeIf { it.lines.first().id <= id }
            val fixed = if (pinned) null else old
            val boundary = fixed?.lines?.last()?.id ?: (id or (GROUP_SIZE - 1).toLong())
            // 换字号或宽度时，让原先贴着下边缘的行成为组的最后一行，组内不再有别的行影响定位。
            val endId = if (anchor != null && anchor >= id) minOf(anchor, boundary) else boundary
            // 一整组仍然相同，且末行刚好就是边界，就不用先遍历一遍再逐行核对。
            if (old != null && old.lines.last().id == endId) {
                val after = start + old.lines.size
                if (after <= lines.size && old.same(lines, start, after)) {
                    updated.add(old)
                    start = after
                    continue
                }
            }
            var end = start + 1
            while (end < lines.size && lines[end].id <= endId) end++
            if (old != null && old.same(lines, start, end)) {
                updated.add(old)
            } else {
                // 不留 subList，免得一组旧行就拖住整份历史快照。
                val key = if (fixed != null && (start == 0 || fixed.lines.first().id == id)) fixed.key else id
                updated.add(Group(key, List(end - start) { lines[start + it] }))
            }
            start = end
        }
        return TerminalBlocks(updated, origin, pinned && anchor == null)
    }

    data class Position(val below: Int, val cut: Int, val anchor: Long? = null)

    /** 懒列表倒序排列，下标 0 是末尾的占位线。按上一帧实际高度还原原来的逐行位置。 */
    fun position(index: Int, offset: Int): Position {
        if (index <= 0 || groups.isEmpty()) return Position(0, offset)
        val pos = (index - 1).coerceAtMost(reversed.lastIndex)
        var below = 0
        if (source != null) {
            below = (reversed.first().lines.last().id - reversed[pos].lines.last().id).toInt()
        } else {
            for (i in 0 until pos) below += reversed[i].lines.size
        }
        val heights = reversed[pos].heights
        var cut = offset
        var anchor = heights.lastIndex
        for (i in heights.lastIndex downTo 1) {
            val height = heights[i]
            if (height <= 0 || cut < height) break
            cut -= height
            anchor--
            below++
        }
        return Position(below, cut, reversed[pos].lines[anchor].id)
    }

    private companion object {
        // 二的幂，行号的低位决定组内位置。
        const val GROUP_SIZE = 8
    }
}

/** 只在一次组合成功提交后换新，计算滚动位置时仍用旧排版。 */
internal class TerminalLayout {
    var shown = TerminalBlocks()
    var geometry: Any? = null
}
