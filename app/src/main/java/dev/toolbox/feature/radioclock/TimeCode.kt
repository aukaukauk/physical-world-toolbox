package dev.toolbox.feature.radioclock

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs

/**
 * 能模仿的授时台。
 *
 * 发出去的不是载波本身（手机放不出几十千赫），而是载波的奇数分之一：功放和线圈漏出来的 3、5、7 次谐波落在载波上。
 * [divisor] 是默认那档（48 kHz 采样下放得出来的最高奇数分频），[alternateDivisor] 给高频放不动的扬声器。
 *
 * @property zone 台站当地时间的时区：码里编的是这个时区的日期和时刻，表自己再按设的城市换算。
 * @property encodesNextMinute 这一分钟里发的是下一分钟的时刻（DCF77、MSF 的协议就是这样）。
 */
enum class TimeStation(
    val carrierHz: Int,
    val divisor: Int,
    val alternateDivisor: Int,
    val zone: ZoneId,
    val encodesNextMinute: Boolean,
) {
    BPC(68_500, 5, 7, ZoneOffset.ofHours(8), false),
    JJY40(40_000, 3, 5, ZoneOffset.ofHours(9), false),
    JJY60(60_000, 3, 5, ZoneOffset.ofHours(9), false),
    WWVB(60_000, 3, 5, ZoneOffset.UTC, false),
    DCF77(77_500, 5, 7, ZoneId.of("Europe/Berlin"), true),
    MSF(60_000, 3, 5, ZoneId.of("Europe/London"), true),
    ;

    /** 发出的声音频率：[alternate] 为假时是默认那档。 */
    fun audioHz(alternate: Boolean): Double = carrierHz.toDouble() / (if (alternate) alternateDivisor else divisor)

    /** 用的是载波的几分之一。 */
    fun divisorOf(alternate: Boolean): Int = if (alternate) alternateDivisor else divisor

    /** 台站在 [epochSecond] 这一刻的 UTC 偏移：「UTC+8」「UTC」「UTC+1」；负的用「−」（U+2212）。 */
    fun offsetLabel(epochSecond: Long): String {
        val total = zone.rules.getOffset(Instant.ofEpochSecond(epochSecond)).totalSeconds
        if (total == 0) return "UTC"
        val sign = if (total > 0) "+" else "−"
        val hours = abs(total) / 3600
        val minutes = abs(total) % 3600 / 60
        return if (minutes == 0) "UTC$sign$hours" else String.format(Locale.ROOT, "UTC%s%d:%02d", sign, hours, minutes)
    }
}

/**
 * 预先算好的一段时码：从 [baseEpochSecond]（UTC 秒，分钟起点）起每秒一个 10 位掩码（[TimeCode.mask]）。
 * 算好后不再改，音频线程直接读；换时间就整张换掉。
 */
class TimeCodeSchedule(val baseEpochSecond: Long, private val masks: IntArray) {

    val seconds: Int get() = masks.size

    /** [epochSecond] 这一秒的掩码；不在这张表里时当作整秒都压低（只出静音）。 */
    fun maskAt(epochSecond: Long): Int {
        val index = epochSecond - baseEpochSecond
        return if (index in 0 until masks.size) masks[index.toInt()] else TimeCode.ALL_LOWERED
    }

    companion object {
        /** 空表：还没算好时用，每一秒都是静音。 */
        val EMPTY = TimeCodeSchedule(0L, IntArray(0))
    }
}

/**
 * 五种授时台的时码。
 *
 * 一分钟 60 个符号（[symbols]），每个符号对应一秒；一秒分成 10 格、每格 100 ms，[mask] 的第 k 位为 1 表示第 k 格压低（静音）。
 * 码里的位按各台公开的格式排，闰秒位、DUT1 一律发 0，JJY 第 15、45 分的呼号不发。
 */
object TimeCode {

    /** 十格全压低。 */
    const val ALL_LOWERED = 0x3FF

    /**
     * [minuteStartEpochSecond]（正在发的这一分钟的起点，UTC 秒）这一分钟的 60 个符号。
     * JJY、WWVB、BPC 编这一分钟；DCF77、MSF 编下一分钟。星期、日序、上下午都按被编的时刻在台站时区里的日期算。
     *
     * 符号：JJY / WWVB 是 `0 1 M`；DCF77 是 `0 1 -`；MSF 是 `M` 和数字 `A + 2B`（0–3）；BPC 是 `S` 和四进制数字 0–3。
     */
    fun symbols(station: TimeStation, minuteStartEpochSecond: Long): String {
        val start = Math.floorDiv(minuteStartEpochSecond, 60L) * 60L
        val encoded = if (station.encodesNextMinute) start + 60 else start
        return when (station) {
            TimeStation.JJY40, TimeStation.JJY60 -> jjy(encoded, station.zone)
            TimeStation.WWVB -> wwvb(encoded)
            TimeStation.DCF77 -> dcf77(encoded, station.zone)
            TimeStation.MSF -> msf(encoded, station.zone)
            TimeStation.BPC -> bpc(encoded, station.zone)
        }
    }

    /** 一个符号压低哪几格。 */
    fun mask(station: TimeStation, symbol: Char): Int = when (station) {
        TimeStation.JJY40, TimeStation.JJY60 -> when (symbol) {
            '0' -> slots(8, 9)
            '1' -> slots(5, 9)
            else -> slots(2, 9)
        }
        TimeStation.WWVB -> when (symbol) {
            '0' -> slots(0, 1)
            '1' -> slots(0, 4)
            else -> slots(0, 7)
        }
        TimeStation.DCF77 -> when (symbol) {
            '0' -> slots(0, 0)
            '1' -> slots(0, 1)
            else -> 0
        }
        TimeStation.MSF -> if (symbol == 'M') {
            slots(0, 4)
        } else {
            val d = symbol - '0'
            1 or ((d and 1) shl 1) or ((d shr 1 and 1) shl 2)
        }
        TimeStation.BPC -> if (symbol == 'S') 0 else slots(0, symbol - '0')
    }

    /** 这一分钟 60 秒的掩码。 */
    fun masks(station: TimeStation, minuteStartEpochSecond: Long): IntArray {
        val s = symbols(station, minuteStartEpochSecond)
        return IntArray(s.length) { mask(station, s[it]) }
    }

    /** 从 [firstMinuteEpochSecond] 所在的分钟起连续 [minutes] 分钟的掩码。 */
    fun schedule(station: TimeStation, firstMinuteEpochSecond: Long, minutes: Int = SCHEDULE_MINUTES): TimeCodeSchedule {
        val base = Math.floorDiv(firstMinuteEpochSecond, 60L) * 60L
        val all = IntArray(minutes * 60)
        for (m in 0 until minutes) masks(station, base + m * 60L).copyInto(all, m * 60)
        return TimeCodeSchedule(base, all)
    }

    /** 一次算多少分钟：最长连续发 30 分钟，多留两分钟。 */
    const val SCHEDULE_MINUTES = 32

    // ── 各台 ──

    private val JJY_MARKERS = intArrayOf(0, 9, 19, 29, 39, 49, 59)

    private fun jjy(epochSecond: Long, zone: ZoneId): String {
        val t = local(epochSecond, zone)
        val c = CharArray(60) { '0' }
        for (p in JJY_MARKERS) c[p] = 'M'
        val minute = bcd(t.minute, 3)
        val hour = bcd(t.hour, 2)
        put(c, minute, 1, 2, 3, 5, 6, 7, 8)
        put(c, hour, 12, 13, 15, 16, 17, 18)
        putDayOfYear(c, t.dayOfYear)
        c[36] = bit(parity(hour))
        c[37] = bit(parity(minute))
        put(c, bcd(t.year % 100, 4), 41, 42, 43, 44, 45, 46, 47, 48)
        put(c, msb(t.dayOfWeek.value % 7, 3), 50, 51, 52)
        return String(c)
    }

    private fun wwvb(epochSecond: Long): String {
        val t = local(epochSecond, ZoneOffset.UTC)
        val c = CharArray(60) { '0' }
        for (p in JJY_MARKERS) c[p] = 'M'
        put(c, bcd(t.minute, 3), 1, 2, 3, 5, 6, 7, 8)
        put(c, bcd(t.hour, 2), 12, 13, 15, 16, 17, 18)
        putDayOfYear(c, t.dayOfYear)
        // DUT1 记为 +0.0：符号位 +、−、+ 是 1、0、1，数值 40–43 全 0
        c[36] = '1'
        c[37] = '0'
        c[38] = '1'
        val yy = t.year % 100
        put(c, msb(yy / 10, 4), 45, 46, 47, 48)
        put(c, msb(yy % 10, 4), 50, 51, 52, 53)
        c[55] = bit(if (t.toLocalDate().isLeapYear) 1 else 0)
        // 美国夏令时：今天（UTC 日期）结束时、开始时各是不是夏令时
        val rules = US_EASTERN.rules
        val dayStart = t.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()
        c[57] = bit(if (rules.isDaylightSavings(dayStart.plusSeconds(86_399))) 1 else 0)
        c[58] = bit(if (rules.isDaylightSavings(dayStart)) 1 else 0)
        return String(c)
    }

    private fun dcf77(epochSecond: Long, zone: ZoneId): String {
        val t = local(epochSecond, zone)
        val rules = zone.rules
        val instant = Instant.ofEpochSecond(epochSecond)
        val c = CharArray(60) { '0' }
        val dst = rules.isDaylightSavings(instant)
        c[16] = bit(if (rules.getOffset(instant) != rules.getOffset(instant.plusSeconds(3_600))) 1 else 0)
        c[17] = bit(if (dst) 1 else 0)
        c[18] = bit(if (dst) 0 else 1)
        c[20] = '1'
        val minute = lsbBcd(t.minute, 3)
        val hour = lsbBcd(t.hour, 2)
        putFrom(c, 21, minute)
        c[28] = bit(parity(minute))
        putFrom(c, 29, hour)
        c[35] = bit(parity(hour))
        val date = lsbBcd(t.dayOfMonth, 2) + lsb(t.dayOfWeek.value, 3) + lsbBcd(t.monthValue, 1) + lsbBcd(t.year % 100, 4)
        putFrom(c, 36, date)
        c[58] = bit(parity(date))
        c[59] = '-'
        return String(c)
    }

    private fun msf(epochSecond: Long, zone: ZoneId): String {
        val t = local(epochSecond, zone)
        val rules = zone.rules
        val instant = Instant.ofEpochSecond(epochSecond)
        val a = IntArray(60)
        val b = IntArray(60)
        val year = bcd(t.year % 100, 4)
        val monthDay = bcd(t.monthValue, 1) + bcd(t.dayOfMonth, 2)
        val weekday = msb(t.dayOfWeek.value % 7, 3)
        val time = bcd(t.hour, 2) + bcd(t.minute, 3)
        year.copyInto(a, 17)
        monthDay.copyInto(a, 25)
        weekday.copyInto(a, 36)
        time.copyInto(a, 39)
        for (s in 53..58) a[s] = 1
        b[53] = if (rules.getOffset(instant) != rules.getOffset(instant.plusSeconds(3_660))) 1 else 0
        b[54] = oddParity(year)
        b[55] = oddParity(monthDay)
        b[56] = oddParity(weekday)
        b[57] = oddParity(time)
        b[58] = if (rules.isDaylightSavings(instant)) 1 else 0
        val c = CharArray(60) { '0' + a[it] + 2 * b[it] }
        c[0] = 'M'
        return String(c)
    }

    private fun bpc(epochSecond: Long, zone: ZoneId): String {
        val t = local(epochSecond, zone)
        val yy = t.year % 100
        val c = CharArray(60)
        for (frame in 0..2) {
            val d = IntArray(20)
            d[1] = frame
            pairs(msb(t.hour % 12, 4)).copyInto(d, 3)
            pairs(msb(t.minute, 6)).copyInto(d, 5)
            pairs(msb(t.dayOfWeek.value, 4)).copyInto(d, 8)
            val p1 = (1..9).sumOf { Integer.bitCount(d[it]) } and 1
            d[10] = (if (t.hour >= 12) 2 else 0) + p1
            pairs(msb(t.dayOfMonth, 6)).copyInto(d, 11)
            pairs(msb(t.monthValue, 4)).copyInto(d, 14)
            pairs(msb(yy and 0x3F, 6)).copyInto(d, 16)
            val p2 = (11..18).sumOf { Integer.bitCount(d[it]) } and 1
            d[19] = (yy shr 6 and 1) * 2 + p2
            for (s in 0 until 20) c[frame * 20 + s] = if (s == 0) 'S' else '0' + d[s]
        }
        return String(c)
    }

    // ── 小工具 ──

    private val US_EASTERN: ZoneId = ZoneId.of("America/New_York")

    private fun local(epochSecond: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochSecond(epochSecond).atZone(zone)

    /** 第 [first]..[last] 格压低。 */
    private fun slots(first: Int, last: Int): Int = ((1 shl (last + 1)) - 1) and ((1 shl first) - 1).inv()

    /** [value] 的低 [n] 位，高位在前。 */
    private fun msb(value: Int, n: Int): IntArray = IntArray(n) { value shr (n - 1 - it) and 1 }

    /** [value] 的低 [n] 位，低位在前。 */
    private fun lsb(value: Int, n: Int): IntArray = IntArray(n) { value shr it and 1 }

    /** 两位十进制的 BCD，高位在前：十位 [tensBits] 位，个位 4 位。 */
    private fun bcd(value: Int, tensBits: Int): IntArray = msb(value / 10, tensBits) + msb(value % 10, 4)

    /** 两位十进制的 BCD，低位在前：个位 4 位，十位 [tensBits] 位。 */
    private fun lsbBcd(value: Int, tensBits: Int): IntArray = lsb(value % 10, 4) + lsb(value / 10, tensBits)

    /** 年内日序（三位 BCD）放进 JJY / WWVB 的 22–23、25–28、30–33 秒。 */
    private fun putDayOfYear(c: CharArray, day: Int) {
        put(c, msb(day / 100, 2), 22, 23)
        put(c, msb(day / 10 % 10, 4), 25, 26, 27, 28)
        put(c, msb(day % 10, 4), 30, 31, 32, 33)
    }

    /** 二进制位每两个合成一个四进制数字（BPC 每秒装 2 位）。 */
    private fun pairs(bits: IntArray): IntArray = IntArray(bits.size / 2) { bits[2 * it] * 2 + bits[2 * it + 1] }

    private fun put(c: CharArray, bits: IntArray, vararg positions: Int) {
        for (i in positions.indices) c[positions[i]] = bit(bits[i])
    }

    private fun putFrom(c: CharArray, start: Int, bits: IntArray) {
        for (i in bits.indices) c[start + i] = bit(bits[i])
    }

    private fun bit(b: Int): Char = if (b != 0) '1' else '0'

    /** 偶校验位：使连同它在内 1 的个数为偶数。 */
    private fun parity(bits: IntArray): Int = bits.sum() and 1

    /** 奇校验位：使连同它在内 1 的个数为奇数。 */
    private fun oddParity(bits: IntArray): Int = 1 - parity(bits)
}
