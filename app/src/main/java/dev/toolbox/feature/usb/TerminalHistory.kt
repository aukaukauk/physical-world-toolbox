package dev.toolbox.feature.usb

import java.util.RandomAccess

/**
 * 行只能加到末尾或改写最后一行。每次发布只复制页目录，继续写共享的尾页时才复制那一页。
 * 已满的页一直只读，最早的一页完全移出窗口就丢弃。不让快照持有缓冲区本身或上一次快照。
 */
internal class TerminalHistory(private val limit: Int) {
    private val pages = ArrayDeque<Array<TerminalLine?>>()
    private val source = Any()
    private var head = 0
    private var count = 0
    private var shared = false
    private var last: TerminalLine? = null

    fun clear() {
        pages.clear()
        head = 0
        count = 0
        shared = false
        last = null
    }

    fun replaceText(text: String) = put(checkNotNull(last).copy(text = text))

    fun put(line: TerminalLine) {
        val append = last?.id != line.id
        if (append) count++
        val slot = (head + count - 1) and MASK
        if (slot == 0 && append) {
            pages.addLast(arrayOfNulls(PAGE))
        } else if (shared) {
            pages[pages.lastIndex] = pages.last().copyOf()
        }
        shared = false
        pages.last()[slot] = line
        last = line
        if (count > limit) {
            count--
            if (++head == PAGE) {
                pages.removeFirst()
                head = 0
            }
        }
    }

    fun snapshot(): List<TerminalLine> {
        if (count == 0) return emptyList()
        shared = true
        return Rows(source, pages.toTypedArray(), head, count)
    }

    internal class Rows(
        val source: Any,
        private val pages: Array<Array<TerminalLine?>>,
        private val head: Int,
        override val size: Int,
    ) : AbstractList<TerminalLine>(), RandomAccess {
        override fun get(index: Int): TerminalLine {
            if (index !in indices) throw IndexOutOfBoundsException("index=$index size=$size")
            val slot = head + index
            return pages[slot ushr SHIFT][slot and MASK]!!
        }

        override fun equals(other: Any?): Boolean {
            if (other === this) return true
            if (other !is Rows || other.source !== source) return super.equals(other)
            // 同一个缓冲区不会重复分配行号。末行行号不变时，前面的行不可能被改写。
            return size == other.size && last() == other.last()
        }

        override fun hashCode(): Int = super.hashCode()
    }

    private companion object {
        const val SHIFT = 4
        const val PAGE = 1 shl SHIFT
        const val MASK = PAGE - 1
    }
}
