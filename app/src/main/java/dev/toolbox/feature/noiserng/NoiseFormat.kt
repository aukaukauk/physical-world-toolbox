package dev.toolbox.feature.noiserng

import java.util.Locale
import kotlin.math.abs

/** 整数范围为什么不能用。 */
enum class RangeError { NOT_INTEGER, OUT_OF_RANGE, MIN_GREATER }

/** 整数输入框的解析结果。 */
sealed interface ParsedInt {
    data class Value(val value: Int) : ParsedInt

    /** 空、或者不是整数。 */
    data object NotInteger : ParsedInt

    /** 是整数，但超出 ±[NoiseParams.INT_LIMIT]。 */
    data object OutOfRange : ParsedInt
}

/** 「最小」「最大」两个框合起来的结果。 */
sealed interface RangeInput {
    data class Valid(val min: Int, val max: Int) : RangeInput {
        /** 有几种可能。 */
        val size: Long get() = max.toLong() - min + 1
    }

    data class Invalid(val error: RangeError) : RangeInput
}

/** 名单：去掉两头空白、丢掉空行后的各项，最多 [NoiseParams.LIST_MAX] 项。 */
data class PickList(val items: List<String>, val truncated: Boolean)

/** 结果、统计数字的格式化，和输入框的解析。数字一律 `Locale.ROOT`，负号显示成「−」（复制的文本用 ASCII 的「-」）。 */
object NoiseFormat {
    const val MINUS = "−"
    private const val ELLIPSIS = "…"

    /** 十六进制每组几个字符。 */
    private const val HEX_GROUP_CHARS = 8

    /** 抽签结果在历史里最多显示几个字符。 */
    private const val PICK_SHORT_CHARS = 12

    /** 显示用的整数：负号是「−」。 */
    fun signed(v: Long): String = if (v < 0) MINUS + (-v).toString() else v.toString()

    /** 十六进制，小写，每 8 个字符一组、组间一个空格（空格也是换行点）。 */
    fun hexGroups(bytes: List<Long>): String = hex(bytes).chunked(HEX_GROUP_CHARS).joinToString(" ")

    /** 复制用：小写、不带空格。 */
    fun hex(bytes: List<Long>): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX_DIGITS[v ushr 4])
            append(HEX_DIGITS[v and 0xF])
        }
    }

    /** 历史里只写前 8 个字符。 */
    fun hexShort(bytes: List<Long>): String {
        val all = hex(bytes)
        return if (all.length > HEX_GROUP_CHARS) all.take(HEX_GROUP_CHARS) + ELLIPSIS else all
    }

    /** 骰子各颗：「3 + 5 + 6」。 */
    fun diceTerms(values: List<Long>): String = values.joinToString(" + ")

    /** 主读数区的骰子：一颗写点数；几颗写「14（3 + 5 + 6）」。 */
    fun diceResult(values: List<Long>): String =
        if (values.size == 1) values[0].toString() else "${values.sum()}（${diceTerms(values)}）"

    /** 历史里的骰子：一颗写点数；几颗写「14（3 5 6）」。 */
    fun diceHistory(values: List<Long>): String =
        if (values.size == 1) values[0].toString() else "${values.sum()}（${values.joinToString(" ")}）"

    /** 抽签结果在历史里过长时截断。 */
    fun pickShort(text: String): String =
        if (text.length > PICK_SHORT_CHARS) text.take(PICK_SHORT_CHARS - 1) + ELLIPSIS else text

    /** 「50.3 %」。 */
    fun percent(ones: Int, n: Int): String = String.format(Locale.ROOT, "%.1f", 100.0 * ones / n) + "\u00A0%"

    /** 带符号的 z：「+2.1」「−0.9」。 */
    fun z(value: Double): String {
        val text = String.format(Locale.ROOT, "%.1f", abs(value))
        return (if (value < 0 && text != "0.0") MINUS else "+") + text
    }

    /** 卡方：一位小数。 */
    fun chi2(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    /** 每符号多少位（千分之一位 → 两位小数）。 */
    fun bitsPerSymbol(milli: Int): String = String.format(Locale.ROOT, "%.2f", milli / 1000.0)

    /** 噪声大小（格）：一位小数。 */
    fun noise(steps: Double): String = String.format(Locale.ROOT, "%.1f", steps)

    /** 平均用几位：两位小数，末尾的 0 去掉但至少留一位（4.0、5.33、8.96）。 */
    fun averageBits(bits: Double): String {
        var text = String.format(Locale.ROOT, "%.2f", bits)
        if (text.endsWith("0")) text = text.dropLast(1)
        return text
    }

    /** 每秒多少位：整数。 */
    fun rate(bitsPerSecond: Double): String = String.format(Locale.ROOT, "%.0f", bitsPerSecond)

    /** 整数输入框：把各种负号和全角数字换成 ASCII，去掉两头空白。 */
    private fun normalize(text: String): String = buildString(text.length) {
        for (c in text.trim()) {
            append(
                when (c) {
                    '−', '－' -> '-'
                    in '０'..'９' -> '0' + (c - '０')
                    else -> c
                },
            )
        }
    }

    /** 解析一个整数：收 `-`、`−`、`－` 和全角数字。 */
    fun parseInt(text: String): ParsedInt {
        val s = normalize(text)
        val digits = if (s.startsWith('-')) s.substring(1) else s
        if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return ParsedInt.NotInteger
        // 前导零去掉后超过 10 位一定超范围；不到 10 位的按 Long 解析不会溢出
        val significant = digits.trimStart('0')
        if (significant.length > 10) return ParsedInt.OutOfRange
        val magnitude = if (significant.isEmpty()) 0L else significant.toLong()
        val value = if (s.startsWith('-')) -magnitude else magnitude
        if (abs(value) > NoiseParams.INT_LIMIT) return ParsedInt.OutOfRange
        return ParsedInt.Value(value.toInt())
    }

    /** 两个框合起来看：先看各自是不是合法整数、在不在范围里，再看最小是否大于最大。 */
    fun checkRange(minText: String, maxText: String): RangeInput {
        val min = parseInt(minText)
        val max = parseInt(maxText)
        for (p in listOf(min, max)) {
            when (p) {
                ParsedInt.NotInteger -> return RangeInput.Invalid(RangeError.NOT_INTEGER)
                ParsedInt.OutOfRange -> return RangeInput.Invalid(RangeError.OUT_OF_RANGE)
                is ParsedInt.Value -> Unit
            }
        }
        val lo = (min as ParsedInt.Value).value
        val hi = (max as ParsedInt.Value).value
        if (lo > hi) return RangeInput.Invalid(RangeError.MIN_GREATER)
        return RangeInput.Valid(lo, hi)
    }

    /**
     * 整数输入框边输入边过滤：只留数字（全角转半角）和开头一个负号（三种负号都收，统一成 `-`），
     * 最多 [NoiseParams.INT_MAX_CHARS] 个字符。
     */
    fun sanitizeIntInput(text: String): String = buildString {
        for (c in text) {
            if (length >= NoiseParams.INT_MAX_CHARS) break
            when (c) {
                '-', '−', '－' -> if (isEmpty()) append('-')
                in '0'..'9' -> append(c)
                in '０'..'９' -> append('0' + (c - '０'))
                else -> Unit
            }
        }
    }

    /** 名单：按行切，去两头空白，丢空行，最多 [NoiseParams.LIST_MAX] 项。 */
    fun parseList(text: String): PickList {
        val all = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return PickList(all.take(NoiseParams.LIST_MAX), all.size > NoiseParams.LIST_MAX)
    }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()
}
