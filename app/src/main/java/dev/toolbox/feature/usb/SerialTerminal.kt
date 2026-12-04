package dev.toolbox.feature.usb

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.util.Locale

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

/** 终端里的一行。[id] 单调递增，列表重组时当键。[event] 只在 [LineKind.INFO] 行上有。 */
data class TerminalLine(val id: Long, val kind: LineKind, val text: String, val event: TerminalEvent? = null)

/**
 * 终端的行缓冲，最多 [maxLines] 行，超出丢最早的。
 *
 * 文本模式：按 UTF-8 增量解码（一个汉字被拆在两次读取里也能拼回来，坏字节显示成 �）；
 * 「\r\n」「\n」「\r」都算换行，「\r」在一次读取的末尾时等下一次看是不是紧跟「\n」；
 * 制表符换成空格，其余控制字符显示成「·」，不让终端乱跳。还没换行的部分留在最后一行上，后面的数据接着写。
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
    private var openLine: StringBuilder? = null
    private var openHex = 0
    private var pendingCr = false
    private val decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var carry = ByteArray(0)

    fun snapshot(): List<TerminalLine> = lines.toList()

    fun receive(data: ByteArray, mode: TerminalMode) {
        if (data.isEmpty()) return
        when (mode) {
            TerminalMode.TEXT -> receiveText(data)
            TerminalMode.HEX -> receiveHex(data)
        }
    }

    fun sent(display: String) = add(LineKind.TX, display, closeOpen = true)

    fun info(event: TerminalEvent, detail: String = "") = add(LineKind.INFO, detail, closeOpen = true, event = event)

    fun clear() {
        lines.clear()
        openLine = null
        openHex = 0
        pendingCr = false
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
            if (pendingCr) {
                pendingCr = false
                if (c == '\n') continue
            }
            when (c) {
                '\r' -> {
                    endTextLine()
                    pendingCr = true
                }
                '\n' -> endTextLine()
                '\t' -> appendText(' ')
                else -> appendText(if (c.isISOControl()) '·' else c)
            }
        }
    }

    private fun appendText(c: Char) {
        val sb = openLine ?: StringBuilder().also {
            openLine = it
            add(LineKind.RX, "", closeOpen = false)
        }
        sb.append(c)
        replaceLast(sb.toString())
    }

    /** 换行：结束当前行；连续空行也要占一行。 */
    private fun endTextLine() {
        if (openLine == null) add(LineKind.RX, "", closeOpen = false)
        openLine = null
    }

    private fun receiveHex(data: ByteArray) {
        openLine = null
        pendingCr = false
        for (b in data) {
            val hex = String.format(Locale.ROOT, "%02X", b.toInt() and 0xFF)
            if (openHex == 0) {
                add(LineKind.RX, hex, closeOpen = false)
            } else {
                replaceLast(lines.last().text + " " + hex)
            }
            openHex = (openHex + 1) % HEX_PER_LINE
        }
    }

    private fun add(kind: LineKind, text: String, closeOpen: Boolean, event: TerminalEvent? = null) {
        if (closeOpen) {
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
        TerminalMode.HEX -> "> " + bytes.joinToString(" ") { String.format(Locale.ROOT, "%02X", it.toInt() and 0xFF) }
    }

    private val SEPARATORS = Regex("""[\s,:;]+""")
}
