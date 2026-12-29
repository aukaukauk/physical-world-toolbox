package dev.toolbox.feature.usb

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/*
 * 串口终端的纯逻辑：收到的字节怎么显示（文本 / 十六进制）、要发的内容怎么变成字节。不碰 Android 对象，单元测试覆盖。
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

/** 正在写的一行：文字、每个字的颜色和光标。命令行回显时会退格、挪光标、改掉前面的字。 */
private class OpenLine {
    private val chars = StringBuilder()
    private val colors = ArrayList<Int>()
    private var cursor = 0

    val text: String get() = chars.toString()

    fun put(c: Char, color: Int) {
        pad()
        if (cursor < chars.length) {
            chars[cursor] = c
            colors[cursor] = color
        } else {
            chars.append(c)
            colors += color
        }
        cursor++
    }

    /** 跳到下一个制表位（每 8 列一个）。 */
    fun tab() {
        moveTo((cursor / 8 + 1) * 8)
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

    /** 在光标处空出 [n] 格，后面的往后挪。 */
    fun insert(n: Int) {
        if (cursor >= chars.length) return
        chars.insert(cursor, " ".repeat(n))
        colors.addAll(cursor, List(n) { AnsiStyle.NONE })
    }

    fun blank(n: Int) = blank(cursor, cursor + n)

    fun spans(): List<ColorSpan> {
        val out = ArrayList<ColorSpan>()
        var start = 0
        while (start < colors.size) {
            var end = start + 1
            while (end < colors.size && colors[end] == colors[start]) end++
            if (colors[start] != AnsiStyle.NONE) out += ColorSpan(start, end, colors[start])
            start = end
        }
        return out
    }

    private fun pad() {
        while (chars.length < cursor) {
            chars.append(' ')
            colors += AnsiStyle.NONE
        }
    }

    private fun blank(from: Int, to: Int) {
        for (i in from until minOf(to, chars.length)) {
            chars[i] = ' '
            colors[i] = AnsiStyle.NONE
        }
    }

    private fun cut(from: Int, to: Int) {
        chars.delete(from, to)
        colors.subList(from, to).clear()
    }

    private companion object {
        /** 光标最远挪到哪：坏数据里的一个大数不该撑出一行几万个空格。 */
        const val MAX_CURSOR = 512
    }
}

/**
 * 终端的行缓冲，最多 [maxLines] 行，超出丢最早的。
 *
 * 文本模式：按 UTF-8 增量解码（一个汉字被拆在两次读取里也能拼回来，坏字节显示成 �）；
 * 「\r\n」「\n」「\r」都算换行，「\r」在一次读取的末尾时等下一次看是不是紧跟「\n」；
 * 制表符跳到下一个 8 列的制表位，退格往回挪一格。还没换行的部分留在最后一行上，后面的数据接着写。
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
    private var openLine: OpenLine? = null

    /** [openLine] 上有新写的、还没抄进 [lines]。 */
    private var uncommitted = false
    private val scanner = AnsiScanner()
    private val style = AnsiStyle()
    private var openHex = 0
    private var pendingCr = false
    private val decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var carry = ByteArray(0)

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
        openLine = null
        uncommitted = false
        openHex = 0
        pendingCr = false
        resetStyle()
        carry = ByteArray(0)
        decoder.reset()
    }

    private fun receiveText(data: ByteArray) {
        openHex = 0
        val input = ByteBuffer.wrap(carry + data)
        val out = CharBuffer.allocate(input.remaining() + 1)
        decoder.decode(input, out, false)
        carry = ByteArray(input.remaining()).also { input.get(it) }
        out.flip()
        while (out.hasRemaining()) {
            val c = out.get()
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
        uncommitted = openLine != null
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
            '\t' -> open().tab()
            '\b' -> openLine?.moveBy(-1)
            else -> open().put(if (c.isISOControl()) '·' else c, style.color)
        }
    }

    private fun control(params: String, final: Char) {
        val first = params.substringBefore(';').toIntOrNull()
        val n = (first ?: 1).coerceIn(1, 512)
        when (final) {
            'm' -> style.apply(params)
            'C' -> open().moveBy(n)
            'D' -> openLine?.moveBy(-n)
            'G' -> openLine?.moveTo(n - 1)
            'K' -> openLine?.erase(first ?: 0)
            'P' -> openLine?.delete(n)
            '@' -> openLine?.insert(n)
            'X' -> openLine?.blank(n)
            'J' -> if (first == 2 || first == 3) {
                lines.clear()
                openLine = null
                uncommitted = false
            }
        }
    }

    private fun open(): OpenLine = openLine ?: OpenLine().also {
        openLine = it
        add(LineKind.RX, "", closeOpen = false)
    }

    /** 把正在写的一行写回列表。 */
    private fun commit() {
        uncommitted = false
        val open = openLine ?: return
        lines.addLast(lines.removeLast().copy(text = open.text, spans = open.spans()))
    }

    private fun resetStyle() {
        scanner.reset()
        style.reset()
    }

    /** 换行：结束当前行；连续空行也要占一行。 */
    private fun endTextLine() {
        if (openLine == null) add(LineKind.RX, "", closeOpen = false) else commit()
        openLine = null
    }

    private fun receiveHex(data: ByteArray) {
        if (uncommitted) commit()
        openLine = null
        pendingCr = false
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
            openLine = null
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
