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
    val lines = splitLines(text)
    val first = lines.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
        ?: return ParseResult.Failed(ImportError.EMPTY)
    return when {
        first.startsWith("Filetype:", ignoreCase = true) -> parseFlipper(lines)
        first.equals(IRDB_HEADER, ignoreCase = true) -> parseIrdb(lines)
        else -> ParseResult.Failed(ImportError.NOT_RECOGNISED)
    }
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
fun parseFlipper(lines: List<String>): ParseResult {
    var headerSeen = false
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

    for ((i, line) in lines.withIndex()) {
        if (line.isEmpty() || line.startsWith("#")) continue
        val colon = line.indexOf(':')
        if (colon < 0) continue
        val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
        val value = line.substring(colon + 1).trim()
        if (!headerSeen) {
            // 第一行必须是 Filetype，而且是红外的那两种
            if (key != "filetype" || value.lowercase(Locale.ROOT) !in FLIPPER_FILETYPES) {
                return ParseResult.Failed(ImportError.NOT_RECOGNISED)
            }
            headerSeen = true
            continue
        }
        if (key == "name") {
            finish()
            if (truncated) break
            current = SignalFields(line = i + 1, name = value)
        } else {
            current?.put(key, value)
        }
    }
    finish()
    if (signals.isEmpty()) return ParseResult.Failed(ImportError.NO_SIGNALS)
    return ParseResult.Ok(ParsedRemote(RemoteFileFormat.FLIPPER, signals, skipped, truncated))
}

/** 一个 .ir 信号读到的原始字段，读完再校验。直接存固定字段，避免每个信号新建 HashMap。 */
private class SignalFields(val line: Int, val name: String) {
    private var type: String? = null
    private var protocol: String? = null
    private var address: String? = null
    private var command: String? = null
    private var frequency: String? = null
    private var data: String? = null
    private var device: String? = null
    private var subdevice: String? = null
    private var function: String? = null

    fun put(key: String, value: String) {
        when (key) {
            "type" -> type = value
            "protocol" -> protocol = value
            "address" -> address = value
            "command" -> command = value
            "frequency" -> frequency = value
            "data" -> data = value
            "device" -> device = value
            "subdevice" -> subdevice = value
            "function" -> function = value
        }
    }

    fun toSignal(): LibrarySignal? {
        if (name.isEmpty()) return null
        val body = when (type?.lowercase(Locale.ROOT)) {
            "parsed" -> {
                val p = protocol?.takeIf { it.isNotEmpty() } ?: return null
                val a = address?.let(::parseLeBytes) ?: return null
                val c = command?.let(::parseLeBytes) ?: return null
                SignalBody.Parsed(p, a, c)
            }
            "raw" -> {
                val carrier = frequency?.toIntOrNull()?.takeIf { it > 0 } ?: return null
                val timings = data?.let(::parseRawTimings) ?: return null
                SignalBody.Raw(carrier, timings)
            }
            // 本应用改过的文件里，IRDB 码表来的键（见 encodeRemoteFile）
            "irdb" -> {
                val p = protocol?.takeIf { it.isNotEmpty() } ?: return null
                val d = device?.toIntOrNull() ?: return null
                val s = subdevice?.toIntOrNull() ?: return null
                val f = function?.toIntOrNull() ?: return null
                SignalBody.Irdb(p, d, s, f)
            }
            else -> return null
        }
        return LibrarySignal(name.take(MAX_SIGNAL_NAME), body)
    }
}

/** 与正则 `\s` 一致的 ASCII 空白判定。 */
private fun isAsciiSpace(c: Char): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

/** 直接扫描正整数序列，零正则、零中间子串分配。 */
private fun parseRawTimings(text: String): List<Int>? {
    val len = text.length
    var i = 0
    val out = ArrayList<Int>(64)
    while (true) {
        while (i < len && isAsciiSpace(text[i])) i++
        if (i >= len) break
        if (out.size >= MAX_RAW_TIMINGS) return null
        if (text[i] == '+') i++
        val start = i
        var value = 0
        while (i < len) {
            val c = text[i]
            if (isAsciiSpace(c)) break
            val digit = c - '0'
            if (digit !in 0..9) return null
            if (value > (Int.MAX_VALUE - digit) / 10) return null
            value = value * 10 + digit
            i++
        }
        if (i == start || value <= 0) return null
        out.add(value)
    }
    return if (out.isEmpty()) null else out
}

private fun hexNibble(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'A'..'F' -> c - 'A' + 10
    in 'a'..'f' -> c - 'a' + 10
    else -> -1
}

/** 「EE 87 00 00」→ 0x87EE：四个两位十六进制字节，低字节在前，读成无符号 32 位。别的写法返回 null。 */
internal fun parseLeBytes(text: String): Long? {
    val len = text.length
    var i = 0
    var acc = 0L
    for (byteIndex in 0 until 4) {
        while (i < len && isAsciiSpace(text[i])) i++
        if (i + 2 > len) return null
        val hi = hexNibble(text[i])
        val lo = hexNibble(text[i + 1])
        if (hi < 0 || lo < 0) return null
        i += 2
        if (i < len && !isAsciiSpace(text[i])) return null
        acc = acc or (((hi shl 4) or lo).toLong() shl (8 * byteIndex))
    }
    while (i < len && isAsciiSpace(text[i])) i++
    return if (i == len) acc else null
}

/**
 * IRDB 的 .csv。表头之前的行（空行、`#` 注释）不看，和 [parseRemoteFile] 认文件的规则一致；没有表头时整个文件都不看。
 * 表头之后每个非空行按逗号拆，最后四段是协议、D、S、F，前面的拼回去当名字（去掉两头的引号），
 * 这样名字里带逗号也不会错位。不足五段、数字不合法的行跳过并记下行号。
 */
fun parseIrdb(lines: List<String>): ParseResult {
    val signals = mutableListOf<LibrarySignal>()
    val skipped = mutableListOf<Int>()
    var truncated = false
    var headerSeen = false
    for ((i, line) in lines.withIndex()) {
        if (line.isEmpty()) continue
        if (!headerSeen) {
            headerSeen = line.equals(IRDB_HEADER, ignoreCase = true)
            continue
        }
        val signal = irdbRow(line)
        when {
            signal == null -> skipped += i + 1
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
    val parts = line.split(',')
    if (parts.size < 5) return null
    val tail = parts.takeLast(4).map { it.trim() }
    val protocol = tail[0].takeIf { it.isNotEmpty() } ?: return null
    val device = tail[1].toIntOrNull() ?: return null
    val subdevice = tail[2].toIntOrNull() ?: return null
    val function = tail[3].toIntOrNull() ?: return null
    val name = parts.dropLast(4).joinToString(",").trim().removeSurrounding("\"").trim()
    if (name.isEmpty()) return null
    return LibrarySignal(name.take(MAX_SIGNAL_NAME), SignalBody.Irdb(protocol, device, subdevice, function))
}
