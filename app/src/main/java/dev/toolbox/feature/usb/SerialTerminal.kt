package dev.toolbox.feature.usb

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/*
 * 串口终端的纯逻辑：收到的字节怎么显示（文本 / 十六进制）、画面跟不跟新来的行、要发的内容怎么变成字节。
 * 不碰 Android 对象，单元测试覆盖。
 */

/** 收到的数据按什么显示。 */
enum class TerminalMode { TEXT, HEX }

/** 文本模式发送时在末尾加什么。 */
enum class LineEnding(val bytes: String) {
    NONE(""),
    CR("\r"),
    LF("\n"),
    CRLF("\r\n"),
}

enum class LineKind { RX, TX, INFO }

/** 终端里的提示行（打开、关闭、出错）。文字由页面按它取，[TerminalLine.text] 是附带的参数（比如线路设置）。 */
enum class TerminalEvent { OPENED, CLOSED, BACKGROUND, LOST, CODING_CHANGED, CODING_REJECTED, WRITE_FAILED }

/** 一行里有颜色的一段，[rgb] 是 `0xRRGGBB`。 */
data class ColorSpan(val start: Int, val end: Int, val rgb: Int)

/** 终端里的一行。[id] 单调递增，列表重组时当键。[event] 只在 [LineKind.INFO] 行上有；[spans] 之外的字用默认颜色。 */
data class TerminalLine(
    val id: Long,
    val kind: LineKind,
    val text: String,
    val event: TerminalEvent? = null,
    val spans: List<ColorSpan> = emptyList(),
) {
    /** 这一行占几列。每来一批数据都要在几百行里找最长的，数过的行记着，不再逐字数。只在主线程上读。 */
    val columns: Int by lazy(LazyThreadSafetyMode.NONE) { TerminalFit.width(text) }
}

/** 正在写的一行：文字、每个字的颜色（原始 IntArray，不装箱）和光标。换行后清零复用，不每行新建。 */
private class OpenLine {
    private val chars = StringBuilder(128)
    private var colors = IntArray(128)
    private var colorCount = 0
    private var cursor = 0

    val text: String get() = chars.toString()

    /** 光标到了一行的上限，再来的字该写到下一行。 */
    val full: Boolean get() = cursor >= TerminalBuffer.LINE_LIMIT

    fun reset() {
        chars.setLength(0)
        colorCount = 0
        cursor = 0
    }

    fun put(c: Char, color: Int) {
        pad()
        if (cursor < chars.length) {
            chars[cursor] = c
            colors[cursor] = color
        } else {
            chars.append(c)
            appendColor(color)
        }
        cursor++
    }

    /** 跳到下一个制表位（每 8 列一个）。一次最多挪 8 列，不受 [MAX_CURSOR] 限制，不然长行后半截的制表符会不见。 */
    fun tab() {
        cursor = (cursor / 8 + 1) * 8
        pad()
    }

    fun moveTo(column: Int) {
        cursor = column.coerceIn(0, maxOf(MAX_CURSOR, chars.length))
    }

    fun moveBy(columns: Int) = moveTo(cursor + columns)

    /** 擦掉一段：0 光标到行末，1 行首到光标，2 整行。 */
    fun erase(mode: Int) {
        when (mode) {
            0 -> if (cursor < chars.length) cut(cursor, chars.length)
            1 -> blank(0, cursor + 1)
            2 -> cut(0, chars.length)
        }
    }

    /** 删掉光标起 [n] 个字，后面的往前补。 */
    fun delete(n: Int) {
        if (cursor < chars.length) cut(cursor, minOf(chars.length, cursor + n))
    }

    /** 在光标处空出 [n] 格，后面的往后挪。挪出一行上限的丢掉，和真的终端挤出右边界一样。 */
    fun insert(n: Int) {
        if (cursor >= chars.length) return
        chars.insert(cursor, " ".repeat(n))
        ensureColorCapacity(colorCount + n)
        System.arraycopy(colors, cursor, colors, cursor + n, colorCount - cursor)
        colors.fill(AnsiStyle.NONE, cursor, cursor + n)
        colorCount += n
        if (chars.length > TerminalBuffer.LINE_LIMIT) cut(TerminalBuffer.LINE_LIMIT, chars.length)
    }

    fun blank(n: Int) = blank(cursor, cursor + n)

    fun spans(): List<ColorSpan> {
        if (colorCount == 0) return emptyList()
        var out: ArrayList<ColorSpan>? = null
        var start = 0
        while (start < colorCount) {
            val c = colors[start]
            var end = start + 1
            while (end < colorCount && colors[end] == c) end++
            if (c != AnsiStyle.NONE) {
                if (out == null) out = ArrayList()
                out += ColorSpan(start, end, c)
            }
            start = end
        }
        return out ?: emptyList()
    }

    private fun appendColor(color: Int) {
        ensureColorCapacity(colorCount + 1)
        colors[colorCount++] = color
    }

    private fun ensureColorCapacity(needed: Int) {
        if (needed <= colors.size) return
        var cap = colors.size * 2
        while (cap < needed) cap *= 2
        colors = colors.copyOf(cap)
    }

    private fun pad() {
        if (chars.length >= cursor) return
        ensureColorCapacity(cursor)
        while (chars.length < cursor) {
            chars.append(' ')
            colors[colorCount++] = AnsiStyle.NONE
        }
    }

    private fun blank(from: Int, to: Int) {
        val end = minOf(to, chars.length)
        for (i in from until end) {
            chars[i] = ' '
            colors[i] = AnsiStyle.NONE
        }
    }

    private fun cut(from: Int, to: Int) {
        chars.delete(from, to)
        val tail = colorCount - to
        if (tail > 0) System.arraycopy(colors, to, colors, from, tail)
        colorCount -= (to - from)
    }

    companion object {
        /** 光标最远挪到哪：坏数据里的一个大数不该撑出一行几万个空格。 */
        const val MAX_CURSOR = 512
    }
}

/**
 * 终端的行缓冲，最多 [maxLines] 行，超出丢最早的。
 *
 * 文本模式：按 UTF-8 增量解码（一个汉字被拆在两次读取里也能拼回来，坏字节显示成 ）；
 * 「\r\n」「\n」「\r」都算换行，「\r」在一次读取的末尾时等下一次看是不是紧跟「\n」；
 * 制表符跳到下一个 8 列的制表位，退格往回挪一格。还没换行的部分留在最后一行上，后面的数据接着写；
 * 写满 [LINE_LIMIT] 个字还不换行就断开，从下一行接着写，颜色照旧，退格、挪光标和擦除从此只管新的这一行。
 * 终端控制码（[AnsiScanner]）：文字颜色照着上，行内的移动和擦除照做，清屏就清空，其余的吃掉不显示；
 * 单个的其他控制字符显示成「·」。
 *
 * 十六进制模式：每行 [HEX_PER_LINE] 个字节，「48 65 6C」这种写法，接着上一次没写满的行。
 *
 * 发出去的内容单独成行（[LineKind.TX]），之前没写完的接收行就此结束。不是线程安全的，调用方加锁。
 */
class TerminalBuffer(private val maxLines: Int = 500) {
    init {
        require(maxLines >= 1) { "至少一行" }
    }

    private val lines = ArrayDeque<TerminalLine>()
    private var nextId = 0L
    private val scratchLine = OpenLine()
    private var lineOpen = false

    /** 正在写的一行有新内容、还没抄进 [lines]。 */
    private var uncommitted = false
    private val scanner = AnsiScanner()
    private val style = AnsiStyle()
    private var openHex = 0
    private var pendingCr = false
    private val decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var carry = ByteArray(0)
    private var decodeOut = CharBuffer.allocate(512)

    fun snapshot(): List<TerminalLine> {
        if (uncommitted) commit()
        return lines.toList()
    }

    fun receive(data: ByteArray, mode: TerminalMode) {
        if (data.isEmpty()) return
        when (mode) {
            TerminalMode.TEXT -> receiveText(data)
            TerminalMode.HEX -> receiveHex(data)
        }
    }

    fun sent(display: String) = add(LineKind.TX, display, closeOpen = true)

    fun info(event: TerminalEvent, detail: String = "") {
        // 重新打开串口时，上一次没收完的控制码和颜色不带过来
        if (event == TerminalEvent.OPENED) resetStyle()
        add(LineKind.INFO, detail, closeOpen = true, event = event)
    }

    fun clear() {
        lines.clear()
        lineOpen = false
        scratchLine.reset()
        uncommitted = false
        openHex = 0
        pendingCr = false
        resetStyle()
        carry = ByteArray(0)
        decoder.reset()
    }

    private fun receiveText(data: ByteArray) {
        openHex = 0
        val bytes = if (carry.isEmpty()) data else carry + data
        val input = ByteBuffer.wrap(bytes)
        val needed = input.remaining() + 1
        if (decodeOut.capacity() < needed) decodeOut = CharBuffer.allocate(needed)
        val out = decodeOut
        out.clear()
        decoder.decode(input, out, false)
        carry = if (input.hasRemaining()) ByteArray(input.remaining()).also { input.get(it) } else EMPTY_BYTES
        out.flip()
        val arr = out.array()
        val limit = out.limit()
        for (i in 0 until limit) {
            val c = arr[i]
            // 绝大多数是普通的字，不为每个字建一个对象
            if (scanner.isPlain(c)) {
                char(c)
                continue
            }
            when (val token = scanner.next(c)) {
                is AnsiToken.Text -> char(token.char)
                is AnsiToken.Control -> control(token.params, token.final)
                AnsiToken.Pending -> Unit
            }
        }
        // 没写完的一行等有人来看（[snapshot]）再拼成字符串：设备一直不换行时，收一截就从头拼一次会越来越慢
        uncommitted = lineOpen
    }

    private fun char(c: Char) {
        if (pendingCr) {
            pendingCr = false
            if (c == '\n') return
        }
        when (c) {
            '\r' -> {
                endTextLine()
                pendingCr = true
            }
            '\n' -> endTextLine()
            '\t' -> openWithRoom().tab()
            '\b' -> if (lineOpen) scratchLine.moveBy(-1)
            else -> {
                // 表情这类一个字占两个 char 的，后一半跟着前一半，不拆到两行上
                val line = if (c.isLowSurrogate()) open() else openWithRoom()
                line.put(if (c.isISOControl()) '·' else c, style.color)
            }
        }
    }

    private fun control(params: String, final: Char) {
        val first = params.substringBefore(';').toIntOrNull()
        val n = (first ?: 1).coerceIn(1, 512)
        when (final) {
            'm' -> style.apply(params)
            'C' -> open().moveBy(n)
            'D' -> if (lineOpen) scratchLine.moveBy(-n)
            'G' -> if (lineOpen) scratchLine.moveTo(n - 1)
            'K' -> if (lineOpen) scratchLine.erase(first ?: 0)
            'P' -> if (lineOpen) scratchLine.delete(n)
            '@' -> if (lineOpen) scratchLine.insert(n)
            'X' -> if (lineOpen) scratchLine.blank(n)
            'J' -> if (first == 2 || first == 3) {
                lines.clear()
                lineOpen = false
                scratchLine.reset()
                uncommitted = false
            }
        }
    }

    private fun open(): OpenLine {
        if (!lineOpen) {
            scratchLine.reset()
            lineOpen = true
            add(LineKind.RX, "", closeOpen = false)
        }
        return scratchLine
    }

    /**
     * 还写得下的那一行：正在写的满了就在这里断开，另起一行。真有字要写时才断，
     * 正好写满又跟着换行的不会多出一个空行。
     */
    private fun openWithRoom(): OpenLine {
        if (lineOpen && scratchLine.full) endTextLine()
        return open()
    }

    /** 把正在写的一行写回列表。 */
    private fun commit() {
        uncommitted = false
        if (!lineOpen) return
        lines.addLast(lines.removeLast().copy(text = scratchLine.text, spans = scratchLine.spans()))
    }

    private fun resetStyle() {
        scanner.reset()
        style.reset()
    }

    /** 换行：结束当前行；连续空行也要占一行。 */
    private fun endTextLine() {
        if (!lineOpen) {
            add(LineKind.RX, "", closeOpen = false)
        } else {
            commit()
            lineOpen = false
            scratchLine.reset()
        }
    }

    private fun receiveHex(data: ByteArray) {
        if (uncommitted) commit()
        lineOpen = false
        scratchLine.reset()
        pendingCr = false
        carry = EMPTY_BYTES
        decoder.reset()
        scanner.reset()
        var from = 0
        // 一次写满一行，不是写一个字节就换一次字符串
        while (from < data.size) {
            val to = minOf(data.size, from + HEX_PER_LINE - openHex)
            val row = StringBuilder(HEX_PER_LINE * 3)
            if (openHex > 0) row.append(lines.last().text)
            for (i in from until to) {
                if (row.isNotEmpty()) row.append(' ')
                row.appendHex(data[i])
            }
            if (openHex == 0) add(LineKind.RX, row.toString(), closeOpen = false) else replaceLast(row.toString())
            openHex = (openHex + to - from) % HEX_PER_LINE
            from = to
        }
    }

    private fun add(kind: LineKind, text: String, closeOpen: Boolean, event: TerminalEvent? = null) {
        if (closeOpen) {
            if (uncommitted) commit()
            lineOpen = false
            scratchLine.reset()
            openHex = 0
            pendingCr = false
        }
        lines.addLast(TerminalLine(nextId++, kind, text, event))
        while (lines.size > maxLines) lines.removeFirst()
    }

    private fun replaceLast(text: String) {
        val last = lines.removeLast()
        lines.addLast(last.copy(text = text))
    }

    companion object {
        /** 十六进制每行几个字节：8 个（23 个字符），窄屏上等宽字体一行放得下。 */
        const val HEX_PER_LINE = 8

        /**
         * 文本模式一行最多几个字。设备一直不换行时这一行只长不断：内存跟着涨，画面每刷新一次还要把整行重新拼、
         * 重新排一遍，越来越慢。日志和表格的一行远到不了这么长；是 8 的倍数，断开以后制表位还对得上。
         */
        const val LINE_LIMIT = 1024

        private val EMPTY_BYTES = ByteArray(0)
    }
}

/**
 * 新行来了，画面要不要跟到最底下。停在最底下就跟；自己往上滑开了就不跟，免得看着看着被拉走；滑回最底下又接着跟。
 *
 * 数据来得快时，往回滑的工夫底下又添了几十行，光看「到没到最底下」永远追不上。所以往回滑时看的是：
 * 开始滑那一刻已经有的行是不是都滑过去了。剩下没看到的全是滑动途中才来的，就算回到底了。
 * 离得远要连着滑好几下，中间停下不到 [PAUSE_MILLIS] 的算同一次；停得更久是在看，再滑重新算起，手指没松开也一样。
 */
class TailFollow {
    /** 画面上这一份的最后一行。 */
    private var shown = -1L

    /** 开始滑那一刻的最后一行。正跟着的时候一直是最新的。 */
    private var start = -1L

    /** 最近一次看到画面在滑是什么时候。 */
    private var movedAt = 0L

    /** 上一次问的时候，底边上是哪一行、它被挡住多少。 */
    private var edge = -1L
    private var edgeCut = 0

    /**
     * 每来一份新内容，在它排版之前问一次；要跟就把画面停到最底下。位置说的都是换上新内容之前的画面。
     *
     * @param first 新内容第一行的 [TerminalLine.id]。
     * @param last 新内容最后一行的。
     * @param below 底边下面有几行完全看不到。
     * @param cut 底边上那一行被挡住多少像素。
     * @param row 一排字多高，像素。
     * @param scrolling 手指正拖着，或者松手以后还在滑。
     * @param backToEnd 最近一下是往最底下滑的。
     * @param now 现在的时刻，毫秒，只用来算隔了多久。
     */
    fun shouldFollow(
        first: Long,
        last: Long,
        below: Int,
        cut: Int,
        row: Float,
        scrolling: Boolean,
        backToEnd: Boolean,
        now: Long,
    ): Boolean {
        if (now - movedAt > PAUSE_MILLIS) start = shown
        // 手指按着不动时也算「正在滑」，要画面真的挪了才算数
        val at = shown - below
        if (scrolling && (at != edge || cut != edgeCut)) movedAt = now
        edge = at
        edgeCut = cut
        // 画面上的行一行都不剩（设备用清屏码整屏重画）：从新的这一屏重新算起。行号是接着往上数的，
        // 和以前的一比，会以为滑过了一整屏
        if (first > shown) start = last
        val atEnd = when {
            // 停着的时候最后一排字还露着就算在最底下：双指缩放时先落下的那根手指，常会把画面带开几个像素
            !scrolling -> below == 0 && cut < row
            below == 0 && cut == 0 -> true
            else -> backToEnd && below < shown - start
        }
        val added = last != shown
        shown = last
        if (atEnd) start = last
        return atEnd && added
    }

    private companion object {
        /** 连着滑的几下之间最多停多久：等上一下滑停、看一眼再滑，也还算接着往回滑。 */
        const val PAUSE_MILLIS = 1_000L
    }
}

object TerminalInput {

    /** 文本 + 行尾 → UTF-8 字节。 */
    fun text(text: String, ending: LineEnding): ByteArray = (text + ending.bytes).toByteArray(Charsets.UTF_8)

    /**
     * 十六进制输入 → 字节。接受「48 65 6c」「0x48,0x65」「48656C」这几种写法（空格、逗号、冒号分隔都行，0x 前缀可有可无）。
     * 有不是十六进制的字符、或者某一段是奇数个数字时为 null；空输入为 null。
     */
    fun hex(text: String): ByteArray? {
        val tokens = text.split(SEPARATORS).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val out = ArrayList<Byte>()
        for (raw in tokens) {
            val t = if (raw.startsWith("0x") || raw.startsWith("0X")) raw.substring(2) else raw
            if (t.isEmpty() || t.length % 2 != 0) return null
            for (i in t.indices step 2) {
                val hi = Character.digit(t[i], 16)
                val lo = Character.digit(t[i + 1], 16)
                if (hi < 0 || lo < 0) return null
                out += ((hi shl 4) or lo).toByte()
            }
        }
        return out.toByteArray()
    }

    /** 发出去的内容在终端里怎么显示：文本原样（行尾写成 ␍␊ 记号），十六进制按「48 65」写。 */
    fun display(bytes: ByteArray, mode: TerminalMode, text: String, ending: LineEnding): String = when (mode) {
        TerminalMode.TEXT -> "> " + text + ending.bytes.replace("\r", "␍").replace("\n", "␊")
        TerminalMode.HEX -> buildString {
            append("> ")
            for (i in bytes.indices) {
                if (i > 0) append(' ')
                appendHex(bytes[i])
            }
        }
    }

    private val SEPARATORS = Regex("""[\s,:;]+""")
}

/** 一个字节写成两位大写十六进制，和 `%02X` 一样。收数据时每个字节都要写一次，不走 `String.format`。 */
private fun StringBuilder.appendHex(b: Byte) {
    val v = b.toInt() and 0xFF
    append(HEX_DIGITS[v shr 4])
    append(HEX_DIGITS[v and 0xF])
}

private const val HEX_DIGITS = "0123456789ABCDEF"
