package dev.toolbox.feature.satpass

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 一颗卫星的两行轨道根数（解析好的数值，加上原文两行，存盘时原样写回）。
 *
 * @property name 第 0 行的名称（去掉开头的「0 」）；只给了两行时为 null。
 * @property epochMillis 根数历元（UTC，毫秒）。
 * @property meanMotionRevPerDay 平均运动（圈 / 天）。
 * @property bstar B* 阻力项（1 / 地球半径）。
 */
internal data class Tle(
    val name: String?,
    val catalogNumber: Int,
    val epochMillis: Long,
    val inclinationDeg: Double,
    val raanDeg: Double,
    val eccentricity: Double,
    val argPerigeeDeg: Double,
    val meanAnomalyDeg: Double,
    val meanMotionRevPerDay: Double,
    val bstar: Double,
    val line1: String,
    val line2: String,
) {
    /** 轨道周期（分钟），按平均运动直接算，不含 SGP4 的修正。 */
    val periodMinutes: Double get() = MINUTES_PER_DAY / meanMotionRevPerDay

    /** 存盘用的原文：有名称时三行，没有时两行。 */
    fun toText(): String = buildString {
        name?.let { append(it).append('\n') }
        append(line1).append('\n').append(line2).append('\n')
    }

    private companion object {
        const val MINUTES_PER_DAY = 1440.0
    }
}

/** 一组两行里出的问题。[lineNumber] 从 1 数，是粘贴文本里的行号。 */
internal sealed interface TleProblem {
    /** 整段文字里没有任何「1 」「2 」开头的相邻两行。 */
    data object NoneFound : TleProblem

    /** 这一行不是 69 个字符（复制时常丢掉连续的空格）。 */
    data class BadLength(val lineNumber: Int) : TleProblem

    /** 这一行的校验位不对。 */
    data class BadChecksum(val lineNumber: Int) : TleProblem

    /** 第二行的卫星编号和第一行不一样。 */
    data class NumberMismatch(val lineNumber: Int) : TleProblem

    /** 这一行某个字段读不出数字。 */
    data class BadField(val lineNumber: Int) : TleProblem
}

/**
 * 解析的结果。
 *
 * @property elements 读出来的卫星，按原文顺序；超出上限丢掉的不在里面。
 * @property problem 第一个出问题的那组；全部正常时为 null。读出了卫星时它只是附带的说明。
 * @property skipped 出了问题、被跳过的组数。
 * @property dropped 超过 [Tle 的上限][TleParser.MAX_ELEMENTS] 被丢掉的颗数（同一颗重复出现不算）。
 */
internal data class TleParseResult(
    val elements: List<Tle>,
    val problem: TleProblem?,
    val skipped: Int,
    val dropped: Int,
)

/** 两行根数的解析和校验。纯函数，不碰 Android。列号见 Spacetrack Report #3 和 CelesTrak 的格式说明。 */
internal object TleParser {

    const val LINE_LENGTH = 69

    /** 一次最多留多少颗；全部在轨卫星上万颗，留多了既占存储也没法选。 */
    const val MAX_ELEMENTS = 200

    /** 国际空间站。 */
    const val ISS = 25544

    /** 天宫空间站核心舱。 */
    const val CSS = 48274

    /** 不管排在第几都留下、并排在选择列表最前面的两颗。 */
    val PREFERRED = listOf(ISS, CSS)

    fun parse(text: String): TleParseResult {
        val lines = text.split('\n').map { it.trimEnd(' ', '\t', '\r') }
        val parsed = ArrayList<Tle>()
        var problem: TleProblem? = null
        var skipped = 0
        var i = 0
        while (i < lines.size - 1) {
            val a = lines[i]
            val b = lines[i + 1]
            if (!a.startsWith("1 ") || !b.startsWith("2 ")) {
                i++
                continue
            }
            val name = lines.getOrNull(i - 1)?.let(::nameOf)
            when (val r = parsePair(name, a, b, i + 1)) {
                is PairResult.Ok -> parsed += r.tle
                is PairResult.Bad -> {
                    if (problem == null) problem = r.problem
                    skipped++
                }
            }
            i += 2
        }
        if (parsed.isEmpty() && problem == null) problem = TleProblem.NoneFound
        val kept = keep(parsed)
        // 重复的那几组不是因为上限丢的，不算进去
        val distinct = parsed.mapTo(HashSet()) { it.catalogNumber }.size
        return TleParseResult(kept, problem, skipped, distinct - kept.size)
    }

    /**
     * 留前 [MAX_ELEMENTS] 颗，外加排在后面的 [PREFERRED]。同一颗出现多次时（拼起来的分组、带好几期根数的文件）
     * 只留历元最新的那组，位置按它第一次出现的算。
     */
    fun keep(all: List<Tle>): List<Tle> {
        val newest = LinkedHashMap<Int, Tle>()
        for (tle in all) {
            val seen = newest[tle.catalogNumber]
            if (seen == null || tle.epochMillis > seen.epochMillis) newest[tle.catalogNumber] = tle
        }
        val unique = newest.values.toList()
        if (unique.size <= MAX_ELEMENTS) return unique
        val head = unique.take(MAX_ELEMENTS)
        val extra = unique.drop(MAX_ELEMENTS).filter { it.catalogNumber in PREFERRED }
        return head + extra
    }

    /** 上一行能不能当名称：非空、不是根数行本身（长度不对、被跳过的根数行也不算）。 */
    private fun nameOf(line: String): String? {
        if (line.isBlank()) return null
        if ((line.startsWith("1 ") || line.startsWith("2 ")) && line.length >= MIN_ELEMENT_LINE) return null
        val trimmed = line.trim()
        val stripped = if (trimmed.startsWith("0 ")) trimmed.substring(2).trim() else trimmed
        return stripped.ifEmpty { null }
    }

    private sealed interface PairResult {
        data class Ok(val tle: Tle) : PairResult
        data class Bad(val problem: TleProblem) : PairResult
    }

    private fun parsePair(name: String?, l1: String, l2: String, firstLine: Int): PairResult {
        if (l1.length != LINE_LENGTH) return PairResult.Bad(TleProblem.BadLength(firstLine))
        if (l2.length != LINE_LENGTH) return PairResult.Bad(TleProblem.BadLength(firstLine + 1))
        if (!checksumOk(l1)) return PairResult.Bad(TleProblem.BadChecksum(firstLine))
        if (!checksumOk(l2)) return PairResult.Bad(TleProblem.BadChecksum(firstLine + 1))
        val n1 = catalogNumber(l1.substring(2, 7)) ?: return PairResult.Bad(TleProblem.BadField(firstLine))
        val n2 = catalogNumber(l2.substring(2, 7)) ?: return PairResult.Bad(TleProblem.BadField(firstLine + 1))
        if (n1 != n2) return PairResult.Bad(TleProblem.NumberMismatch(firstLine + 1))
        val epoch = epochMillis(l1.substring(18, 20), l1.substring(20, 32))
            ?: return PairResult.Bad(TleProblem.BadField(firstLine))
        val bstar = exponential(l1.substring(53, 61)) ?: return PairResult.Bad(TleProblem.BadField(firstLine))
        val incl = number(l2, 8, 16)
        val raan = number(l2, 17, 25)
        val ecc = l2.substring(26, 33).trim().takeIf { it.all(Char::isDigit) && it.isNotEmpty() }?.let { "0.$it".toDouble() }
        val argp = number(l2, 34, 42)
        val mean = number(l2, 43, 51)
        val motion = number(l2, 52, 63)
        if (incl == null || raan == null || ecc == null || argp == null || mean == null || motion == null || motion <= 0.0) {
            return PairResult.Bad(TleProblem.BadField(firstLine + 1))
        }
        return PairResult.Ok(Tle(name, n1, epoch, incl, raan, ecc, argp, mean, motion, bstar, l1, l2))
    }

    /** 校验位：前 68 个字符里的数字相加，每个负号算 1，模 10 等于第 69 个字符。 */
    fun checksumOk(line: String): Boolean {
        if (line.length != LINE_LENGTH) return false
        val expected = line[LINE_LENGTH - 1].digitToIntOrNull() ?: return false
        return checksumOf(line) == expected
    }

    fun checksumOf(line: String): Int {
        var sum = 0
        for (k in 0 until LINE_LENGTH - 1) {
            val c = line[k]
            if (c.isDigit()) sum += c - '0' else if (c == '-') sum += 1
        }
        return sum % 10
    }

    /** 编号五位：全数字，或者开头一个字母（Alpha-5：A = 10 … Z = 33，跳过 I 和 O）。 */
    private fun catalogNumber(field: String): Int? {
        val f = field.trim()
        if (f.isEmpty()) return null
        f.toIntOrNull()?.let { return it }
        val head = f[0]
        val rest = f.substring(1).toIntOrNull() ?: return null
        if (head !in 'A'..'Z' || head == 'I' || head == 'O') return null
        var value = head - 'A' + 10
        if (head > 'I') value--
        if (head > 'O') value--
        return value * 10_000 + rest
    }

    /** 历元：两位年（≥ 57 是 19xx）+ 一年中的第几天（带小数，1 月 1 日 0 时是 1.0）。 */
    fun epochMillis(yearField: String, dayField: String): Long? {
        val yy = yearField.trim().toIntOrNull() ?: return null
        val day = dayField.trim().toDoubleOrNull() ?: return null
        if (day < 1.0 || day >= 367.0) return null
        val year = if (yy >= 57) 1900 + yy else 2000 + yy
        val start = LocalDate.of(year, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return start + ((day - 1.0) * MILLIS_PER_DAY).roundToLong()
    }

    /** 「假设小数点」加指数的写法：` 66816-4` = 0.66816e−4，`-11606-4` = −0.11606e−4。 */
    fun exponential(field: String): Double? {
        val f = field.trimEnd()
        if (f.isBlank()) return 0.0
        val sign = when (f[0]) {
            '-' -> -1.0
            ' ', '+' -> 1.0
            else -> if (f[0].isDigit()) 1.0 else return null
        }
        val body = if (f[0].isDigit()) f else f.substring(1)
        if (body.length < 3) return null
        val mantissa = body.substring(0, body.length - 2).trim()
        val exponent = body.substring(body.length - 2).replace('+', ' ').trim().toIntOrNull() ?: return null
        if (mantissa.isEmpty() || !mantissa.all(Char::isDigit)) return null
        return sign * "0.$mantissa".toDouble() * 10.0.pow(exponent)
    }

    private fun number(line: String, from: Int, to: Int): Double? = line.substring(from, to).trim().toDoubleOrNull()

    private const val MILLIS_PER_DAY = 86_400_000.0

    /** 「1 」「2 」开头、至少这么长的行当作（可能抄坏了的）根数行，不拿来当下一组的名称。 */
    private const val MIN_ELEMENT_LINE = 60
}
