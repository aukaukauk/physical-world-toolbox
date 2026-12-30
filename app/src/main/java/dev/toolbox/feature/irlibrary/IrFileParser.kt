package dev.toolbox.feature.irlibrary

import java.util.Locale

// 遥控器文件的解析：Flipper Zero 的 .ir 文件和 IRDB 的 .csv 码表。只读文字，不碰安卓接口。
// .ir 的格式见 Flipper 固件的 documentation/file_formats/InfraredFileFormats.md；
// .csv 是 probonopd/irdb 的码表格式（functionname,protocol,device,subdevice,function）。

/** 一个文件最多导入多少个信号：两列按键已经是一百行，页面不是懒加载的。 */
const val MAX_SIGNALS = 200

/** 原始码最多多少段亮灭（Flipper 文档写明的上限）。 */
const val MAX_RAW_TIMINGS = 1024

/** 信号名最多多少个字符，长的截断。 */
const val MAX_SIGNAL_NAME = 40

/** 一个信号的内容。 */
sealed interface SignalBody {
    /**
     * .ir 里 `type: parsed` 的信号：协议名照文件原样，地址和命令是文件里四个字节按低字节在前读出的无符号 32 位数。
     */
    data class Parsed(val protocol: String, val address: Long, val command: Long) : SignalBody

    /** .ir 里 `type: raw` 的信号：载波和亮灭交替（从亮开始）的时长，单位微秒。 */
    data class Raw(val carrierHz: Int, val timingsMicros: List<Int>) : SignalBody

    /** IRDB 码表的一行：协议名照原样，D、S、F 是十进制整数（S 可以是 −1，表示没有子设备号）。 */
    data class Irdb(val protocol: String, val device: Int, val subdevice: Int, val function: Int) : SignalBody
}

/** 文件里的一个键。重名允许（通用库文件里有很多个 Power），靠在列表里的位置区分。 */
data class LibrarySignal(val name: String, val body: SignalBody)

enum class RemoteFileFormat { FLIPPER, IRDB }

/**
 * 解析出来的一个遥控器。
 *
 * @property skippedAt 看不懂、被跳过的那些段的行号（从 1 数；.ir 是它 `name:` 所在的行，.csv 是那一行）。
 * @property truncated 超过 [MAX_SIGNALS] 个，只留了前面的。
 */
data class ParsedRemote(
    val format: RemoteFileFormat,
    val signals: List<LibrarySignal>,
    val skippedAt: List<Int> = emptyList(),
    val truncated: Boolean = false,
)

/** 文件本身就读不成遥控器的原因。 */
enum class ImportError { EMPTY, NOT_RECOGNISED, NO_SIGNALS }

sealed interface ParseResult {
    data class Ok(val remote: ParsedRemote) : ParseResult
    data class Failed(val error: ImportError) : ParseResult
}

private const val IRDB_HEADER = "functionname,protocol,device,subdevice,function"

/** 认文件：第一个有内容的行以 `Filetype:` 开头的按 .ir 读，是 IRDB 的表头的按 .csv 读。 */
fun parseRemoteFile(text: String): ParseResult {
    val lines = RemoteLines(text)
    while (lines.next()) {
        if (lines.comment) continue
        return when {
            lines.startsWith("Filetype:") -> parseFlipper(lines)
            lines.length == IRDB_HEADER.length && lines.startsWith(IRDB_HEADER) -> parseIrdb(lines)
            else -> ParseResult.Failed(ImportError.NOT_RECOGNISED)
        }
    }
    return ParseResult.Failed(ImportError.EMPTY)
}

/**
 * 逐行移动两个下标。只在需要时取字段值，长的原始波形直接读原文；
 * 到了键数上限不再切分后面的行。只按换行符拆，和 [splitLines] 一样。
 */
private class RemoteLines(val text: String) {
    var number = 0
        private set
    var start = 0
        private set
    var end = 0
        private set
    private var cursor = if (text.startsWith('\uFEFF')) 1 else 0
    val length get() = end - start
    val comment get() = text[start] == '#'

    fun next(): Boolean {
        while (cursor < text.length) {
            number++
            start = cursor
            val newline = text.indexOf('\n', start)
            end = if (newline < 0) text.length else newline
            cursor = end + 1
            while (start < end && text[start].isWhitespace()) start++
            while (start < end && text[end - 1].isWhitespace()) end--
            if (start < end) return true
        }
        return false
    }

    fun startsWith(prefix: String) = length >= prefix.length && text.startsWith(prefix, start, ignoreCase = true)
}

/** 去掉开头的 BOM，按 `\n` 分行，每行去掉首尾空白（含 Windows 的 `\r`）。下标 + 1 就是行号。 */
internal fun splitLines(text: String): List<String> = text.removePrefix("\uFEFF").split('\n').map { it.trim() }

private val FLIPPER_FILETYPES = setOf("ir signals file", "ir library file")

/**
 * Flipper 的 .ir。`#` 开头的行是注释；其余行在第一个冒号处拆成键（不分大小写）和值。
 * 每个 `name:` 开始一个新信号。缺字段、数字不合法的信号整个跳过并记下行号。
 * 除了 Flipper 的 `parsed`、`raw`，还认本应用改过的文件里的 `irdb`（IRDB 码表来的键）。
 * 文件中途再出现的 `Filetype:` / `Version:`（两个文件拼在一起）当成不认识的键忽略。
 */
private fun parseFlipper(lines: RemoteLines): ParseResult {
    val text = lines.text
    val headerColon = lines.start + "Filetype".length
    val fileType = text.substring(headerColon + 1, lines.end).trim().lowercase(Locale.ROOT)
    if (text.substring(lines.start, headerColon).lowercase(Locale.ROOT) != "filetype" || fileType !in FLIPPER_FILETYPES) {
        return ParseResult.Failed(ImportError.NOT_RECOGNISED)
    }
    val signals = mutableListOf<LibrarySignal>()
    val skipped = mutableListOf<Int>()
    var truncated = false
    var current: SignalFields? = null

    fun finish() {
        val fields = current ?: return
        current = null
        if (truncated) return
        val signal = fields.toSignal()
        when {
            signal == null -> skipped += fields.line
            signals.size >= MAX_SIGNALS -> truncated = true
            else -> signals += signal
        }
    }

    while (lines.next()) {
        if (lines.comment) continue
        var colon = lines.start
        while (colon < lines.end && text[colon] != ':') colon++
        if (colon == lines.end) continue
        val key = text.substring(lines.start, colon).trim().lowercase(Locale.ROOT)
        var from = colon + 1
        while (from < lines.end && text[from].isWhitespace()) from++
        if (key == "name") {
            finish()
            if (truncated) break
            current = SignalFields(lines.number, text.substring(from, lines.end))
        } else {
            current?.set(key, text, from, lines.end)
        }
    }
    finish()
    if (signals.isEmpty()) return ParseResult.Failed(ImportError.NO_SIGNALS)
    return ParseResult.Ok(ParsedRemote(RemoteFileFormat.FLIPPER, signals, skipped, truncated))
}

/** 一个 .ir 信号读到的原始字段，读完再校验。 */
private class SignalFields(val line: Int, val name: String) {
    private var type: String? = null
    private var protocol: String? = null
    private var address: String? = null
    private var command: String? = null
    private var frequency: String? = null
    private var timings: List<Int>? = null
    private var device: String? = null
    private var subdevice: String? = null
    private var function: String? = null

    fun set(key: String, text: String, start: Int, end: Int) {
        when (key) {
            "type" -> type = text.substring(start, end)
            "protocol" -> protocol = text.substring(start, end)
            "address" -> address = text.substring(start, end)
            "command" -> command = text.substring(start, end)
            "frequency" -> frequency = text.substring(start, end)
            "data" -> timings = parseTimings(text, start, end)
            "device" -> device = text.substring(start, end)
            "subdevice" -> subdevice = text.substring(start, end)
            "function" -> function = text.substring(start, end)
        }
    }

    fun toSignal(): LibrarySignal? {
        if (name.isEmpty()) return null
        val body = when (type?.lowercase(Locale.ROOT)) {
            "parsed" -> {
                val protocol = protocol?.takeIf { it.isNotEmpty() } ?: return null
                val address = address?.let(::parseLeBytes) ?: return null
                val command = command?.let(::parseLeBytes) ?: return null
                SignalBody.Parsed(protocol, address, command)
            }
            "raw" -> {
                val carrier = frequency?.toIntOrNull()?.takeIf { it > 0 } ?: return null
                SignalBody.Raw(carrier, timings ?: return null)
            }
            // 本应用改过的文件里，IRDB 码表来的键（见 encodeRemoteFile）
            "irdb" -> {
                val protocol = protocol?.takeIf { it.isNotEmpty() } ?: return null
                val device = device?.toIntOrNull() ?: return null
                val subdevice = subdevice?.toIntOrNull() ?: return null
                val function = function?.toIntOrNull() ?: return null
                SignalBody.Irdb(protocol, device, subdevice, function)
            }
            else -> return null
        }
        return LibrarySignal(name.take(MAX_SIGNAL_NAME), body)
    }
}

private val WHITESPACE = Regex("\\s+")

// 常用的空格和制表符不建匹配器。其他字符遵循当前运行库原有的正则语义。
private fun Char.isSeparator(): Boolean =
    this == ' ' || this in '\t'..'\r' || (code > 127 && WHITESPACE.matches(toString()))

private fun Char.hex(): Int = when (this) {
    in '0'..'9' -> this - '0'
    in 'A'..'F' -> this - 'A' + 10
    in 'a'..'f' -> this - 'a' + 10
    else -> -1
}

/** 「EE 87 00 00」→ 0x87EE：四个两位十六进制字节，低字节在前，读成无符号 32 位。别的写法返回 null。 */
internal fun parseLeBytes(text: String): Long? {
    var i = 0
    var value = 0L
    for (shift in 0..24 step 8) {
        while (i < text.length && text[i].isSeparator()) i++
        if (i + 1 >= text.length) return null
        val hi = text[i++].hex()
        val lo = text[i++].hex()
        if (hi < 0 || lo < 0 || i < text.length && !text[i].isSeparator()) return null
        value = value or ((hi * 16L + lo) shl shift)
    }
    while (i < text.length && text[i].isSeparator()) i++
    return value.takeIf { i == text.length }
}

/** 只读到超出段数的那一项。像 toIntOrNull 一样允许正号和十进制数字，拒绝零、负数和溢出。 */
private fun parseTimings(text: String, start: Int, end: Int): List<Int>? {
    val values = IntArray(minOf(MAX_RAW_TIMINGS, (end - start) / 2 + 1))
    var i = start
    var size = 0
    while (i < end) {
        if (text[i].isSeparator()) {
            i++
            continue
        }
        if (size == values.size) return null
        if (text[i] == '+') i++
        var value = 0L
        while (i < end && !text[i].isSeparator()) {
            val digit = text[i++].digitToIntOrNull() ?: return null
            value = value * 10 + digit
            if (value > Int.MAX_VALUE) return null
        }
        if (value == 0L) return null
        values[size++] = value.toInt()
    }
    if (size == 0) return null
    return (if (size == values.size) values else values.copyOf(size)).asList()
}

/**
 * IRDB 的 .csv。表头之前的行（空行、`#` 注释）不看，和 [parseRemoteFile] 认文件的规则一致；没有表头时整个文件都不看。
 * 表头之后每个非空行按逗号拆，最后四段是协议、D、S、F，前面的拼回去当名字（去掉两头的引号），
 * 这样名字里带逗号也不会错位。不足五段、数字不合法的行跳过并记下行号。
 */
private fun parseIrdb(lines: RemoteLines): ParseResult {
    val signals = mutableListOf<LibrarySignal>()
    val skipped = mutableListOf<Int>()
    var truncated = false
    while (lines.next()) {
        val signal = irdbRow(lines.text.substring(lines.start, lines.end))
        when {
            signal == null -> skipped += lines.number
            signals.size >= MAX_SIGNALS -> {
                truncated = true
                break
            }
            else -> signals += signal
        }
    }
    if (signals.isEmpty()) return ParseResult.Failed(ImportError.NO_SIGNALS)
    return ParseResult.Ok(ParsedRemote(RemoteFileFormat.IRDB, signals, skipped, truncated))
}

private fun irdbRow(line: String): LibrarySignal? {
    val functionAt = line.lastIndexOf(',')
    val subdeviceAt = line.lastIndexOf(',', functionAt - 1)
    val deviceAt = line.lastIndexOf(',', subdeviceAt - 1)
    val protocolAt = line.lastIndexOf(',', deviceAt - 1)
    if (protocolAt <= 0) return null
    val protocol = line.substring(protocolAt + 1, deviceAt).trim().takeIf { it.isNotEmpty() } ?: return null
    val device = line.substring(deviceAt + 1, subdeviceAt).trim().toIntOrNull() ?: return null
    val subdevice = line.substring(subdeviceAt + 1, functionAt).trim().toIntOrNull() ?: return null
    val function = line.substring(functionAt + 1).trim().toIntOrNull() ?: return null
    val name = line.substring(0, protocolAt).trim().removeSurrounding("\"").trim()
    if (name.isEmpty()) return null
    return LibrarySignal(name.take(MAX_SIGNAL_NAME), SignalBody.Irdb(protocol, device, subdevice, function))
}
