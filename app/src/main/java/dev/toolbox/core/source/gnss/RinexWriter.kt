package dev.toolbox.core.source.gnss

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/*
 * RINEX 3.05 观测文件（混合星座 M）的写出器。纯 Kotlin，往 [RinexOutput] 里写，单元测试逐列核对。
 *
 * 文件的样子：
 *
 * ```
 *      3.05           OBSERVATION DATA    M                   RINEX VERSION / TYPE
 * …（程序、注释、接收机型号、APPROX POSITION XYZ 写 0、天线偏移 0）
 * G    8 C1C L1C D1C S1C C5Q L5Q D5Q S5Q                      SYS / # / OBS TYPES    ┐
 * …（各系统的观测码、SYS / PHASE SHIFT、GLONASS SLOT / FRQ #）                          │ 动态区：定长 [DYNAMIC_LINES] 行，
 * （不够的行用空的 COMMENT 补齐）                                       COMMENT          ┘ 出现新观测码时原地重写
 * DBHZ                                                        SIGNAL STRENGTH UNIT
 *   2026    12     4     2    15   36.0000000     GPS         TIME OF FIRST OBS
 *                                                             GLONASS COD/PHS/BIS
 *                                                             END OF HEADER
 * > 2026 12 04 02 15 36.0000000  0 12
 * G05  21234567.123   111587654.321 7     -1234.567          45.200
 * …
 * ```
 *
 * - 头部在第一个能写的历元到来时才写（`TIME OF FIRST OBS` 要等到那时才知道）。每行 80 列（60 列内容 + 20 列标签），
 *   换行用 LF。
 * - 观测码表是「只增不减」的：第一次见到某个观测码时追加到这个系统的表尾，原地重写动态区（定长，字节数不变），
 *   再写这个历元。之前的历元那几列本来就是空的，RINEX 允许省掉行尾的空格，所以老历元照样合法。
 *   动态区满了（极少见）就不再收新的观测码，那一路信号不写，计数。
 * - 每个历元一次 [RinexOutput.append]，整段写完才算数；调用方（录制附件）保证写到一半出错时截回去。
 *   进程中途被杀时文件到最后一个完整历元为止都是合法的：头部里没有事后才知道的东西
 *   （不写 `TIME OF LAST OBS`、`# OF SATELLITES`、`INTERVAL` 这些可选项）。
 * - 钟不可用（没有 `fullBiasNanos`）的历元、一条能写的观测量也没有的历元、时间不比上一个晚的历元跳过并计数。
 *
 * 线程：不是线程安全的，一个写出器只在一个线程上用（录制附件的写盘协程）。
 */

/** RINEX 写到哪里：只追加，或者原地改已经写下的字节。 */
interface RinexOutput {
    val size: Long
    fun append(bytes: ByteArray)
    fun overwrite(position: Long, bytes: ByteArray)
}

/** 头部里的程序和接收机信息。只能是 ASCII，别的字符换成「_」。 */
data class RinexInfo(
    val program: String,
    val receiverType: String,
    val receiverVersion: String,
    val createdAtEpochMillis: Long,
    val runBy: String = "",
)

/** 写到现在的统计（页面上显示）。 */
data class RinexStats(
    val epochsWritten: Int = 0,
    /** 钟不可用（没有 `fullBiasNanos`）跳过的历元。 */
    val skippedNoClock: Int = 0,
    /** 一条能写进 RINEX 的观测量也没有，跳过的历元。 */
    val skippedEmpty: Int = 0,
    /** 时间不比上一个历元晚，跳过的历元。 */
    val skippedOutOfOrder: Int = 0,
    /** 最近一个写下的历元有几颗卫星。 */
    val lastSatellites: Int = 0,
    /** GLONASS 不知道轨位号（svid 93–106）没写的观测量条数（累计）。 */
    val unknownSlot: Int = 0,
    /** 卫星号、频点、观测码对不上没写的观测量条数（累计）。 */
    val unmapped: Int = 0,
    /** 动态区满了没写的观测量条数（累计）。 */
    val noRoom: Int = 0,
)

/** 动态区（观测码表、相位修正、GLONASS 频道）的固定行数。七个系统每个三个频点也用不完。 */
const val DYNAMIC_LINES = 48

private const val NL = "\n"

/** 一行头部：60 列内容（截断或补空格）+ 20 列标签。 */
internal fun headerLine(content: String, label: String): String =
    ascii(content).take(60).padEnd(60) + label.padEnd(20) + NL

/** 只留可打印的 ASCII（RINEX 是 ASCII 文件）。 */
internal fun ascii(text: String): String = buildString(text.length) {
    for (ch in text) append(if (ch in ' '..'~') ch else '_')
}

/** F14.3；放不下（≥ 1e10 或 ≤ −1e9）、非有限值时是 14 个空格。 */
internal fun f14(value: Double?): String = buildString(14) { appendObservation(value) }

private fun StringBuilder.appendObservation(value: Double?) {
    val begin = length
    append(BLANK14)
    if (value == null || !value.isFinite()) return
    val negative = value.toRawBits() < 0
    val absolute = abs(value)
    val limit = if (negative) 1_000_000_000L else 10_000_000_000L
    if (absolute >= limit) return
    val scaled = absolute * 1000
    var units = scaled.toLong()
    val fraction = scaled - units
    // 最大 10¹³ 附近一个浮点间隔不到 0.002。靠近半格时交回平台格式化器，包含舍入后超宽的情况。
    if (abs(fraction - .5) < .01) {
        val original = String.format(Locale.ROOT, "%14.3f", value)
        if (original.length == 14) replace(begin, length, original)
        return
    }
    if (fraction > .5) units++
    if (units >= limit * 1000) return
    var index = length
    repeat(3) {
        this[--index] = '0' + (units % 10).toInt()
        units /= 10
    }
    this[--index] = '.'
    do {
        this[--index] = '0' + (units % 10).toInt()
        units /= 10
    } while (units != 0L)
    if (negative) this[index - 1] = '-'
}

private const val BLANK14 = "              "

/** GPS 时的纳秒（从 1980-01-06 起）→ 日历时刻（GPS 时间尺度，不加闰秒）。先取整到 100 ns（F11.7 的分辨率）。 */
internal fun gpsCalendar(gpsNanos: Long): Pair<LocalDateTime, Long> {
    val rounded = Math.floorDiv(gpsNanos + 50, 100L) * 100L
    val seconds = Math.floorDiv(rounded, 1_000_000_000L)
    val nanos = Math.floorMod(rounded, 1_000_000_000L)
    return GPS_EPOCH.plusSeconds(seconds) to nanos
}

private val GPS_EPOCH: LocalDateTime = LocalDateTime.of(1980, 1, 6, 0, 0, 0)

/** 「秒」那一格：F11.7 / F13.7 用的「36.0000000」。 */
private fun secondsText(t: LocalDateTime, nanos: Long, width: Int): String {
    val hundreds = nanos / 100
    val text = String.format(Locale.ROOT, "%d.%07d", t.second, hundreds)
    return text.padStart(width)
}

/** 历元行：`> yyyy mm dd hh mm ss.sssssss  f nnn`（A1,1X,I4,4(1X,I2.2),F11.7,2X,I1,I3）。 */
internal fun epochLine(gpsNanos: Long, flag: Int, satellites: Int): String {
    val (t, nanos) = gpsCalendar(gpsNanos)
    return String.format(
        Locale.ROOT, "> %4d %02d %02d %02d %02d%s  %1d%3d",
        t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, secondsText(t, nanos, 11), flag, satellites,
    ) + NL
}

/** `TIME OF FIRST OBS`：5I6,F13.7,5X,A3。 */
internal fun timeOfFirstObs(gpsNanos: Long): String {
    val (t, nanos) = gpsCalendar(gpsNanos)
    val content = String.format(Locale.ROOT, "%6d%6d%6d%6d%6d", t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute) +
        secondsText(t, nanos, 13) + "     GPS"
    return headerLine(content, "TIME OF FIRST OBS")
}

/** `SYS / # / OBS TYPES`：A1,2X,I3,13(1X,A3)，续行 6X,13(1X,A3)。 */
internal fun obsTypeLines(system: Char, types: List<String>): List<String> {
    val chunks = types.chunked(TYPES_PER_LINE).ifEmpty { listOf(emptyList()) }
    return chunks.mapIndexed { i, chunk ->
        val head = if (i == 0) String.format(Locale.ROOT, "%c  %3d", system, types.size) else "      "
        headerLine(head + chunk.joinToString("") { " $it" }, "SYS / # / OBS TYPES")
    }
}

/** `SYS / PHASE SHIFT`：A1,1X,A3,1X,F8.5；参考信号也写出 0.00000（明确「没加修正」，而不是「不知道」）。 */
internal fun phaseShiftLine(system: Char, type: String, shift: Double): String =
    headerLine("$system $type " + String.format(Locale.ROOT, "%8.5f", shift), "SYS / PHASE SHIFT")

/** `GLONASS SLOT / FRQ #`：I3,1X,8(A1,I2.2,1X,I2,1X)，续行 4X,8(…)。没有 GLONASS 时写一行 0。 */
internal fun glonassSlotLines(slots: Map<Int, Int>): List<String> {
    val sorted = slots.toSortedMap().entries.toList()
    val chunks = sorted.chunked(SLOTS_PER_LINE).ifEmpty { listOf(emptyList()) }
    return chunks.mapIndexed { i, chunk ->
        val head = if (i == 0) String.format(Locale.ROOT, "%3d ", sorted.size) else "    "
        val body = chunk.joinToString("") { (slot, k) -> String.format(Locale.ROOT, "R%02d %2d ", slot, k) }
        headerLine(head + body, "GLONASS SLOT / FRQ #")
    }
}

/**
 * 一颗卫星的一行：`G05` 后面每个观测码 16 列（F14.3 + LLI + SSI），顺序和这个系统的观测码表一致；
 * 没有的格子留空，行尾的空格去掉。
 */
internal fun satelliteLine(satellite: String, fields: List<Field?>): String {
    return buildString { appendSatellite(satellite, fields) }
}

private fun StringBuilder.appendSatellite(satellite: String, fields: List<Field?>) {
    append(satellite)
    for (i in fields.indices) {
        val f = fields[i]
        appendObservation(f?.value)
        append(if (f != null && f.lli > 0) ('0' + f.lli) else ' ')
        append(if (f != null && f.ssi > 0) ('0' + f.ssi) else ' ')
    }
    while (isNotEmpty() && last() == ' ') setLength(length - 1)
    append(NL)
}

/** 一格观测值：数值、失锁指示（只给载波相位）、信号强度指示（0 表示空）。 */
internal data class Field(val value: Double?, val lli: Int = 0, val ssi: Int = 0)

private const val TYPES_PER_LINE = 13
private const val SLOTS_PER_LINE = 8

/** 同一个观测码的伪距、相位（如有）、多普勒、信号强度总是一起加入。更新前后共用不变的条目。 */
private data class Dynamic(
    val types: Map<Char, List<String>>,
    val shifts: Map<Char, Map<String, Double>>,
    val slots: Map<Int, Int>,
) {
    /** 已登记返回自身，新增成功返回新表，头部放不下返回 null。未写出整行前不改原表。 */
    fun accept(signal: RinexSignal): Dynamic? {
        val system = signal.system
        val observations = types[system].orEmpty()
        val range = "C${signal.code}"
        val addCode = range !in observations
        val channel = signal.glonassChannel
        val addSlot = system == 'R' && channel != null && slots[signal.prn] != channel
        if (!addCode && !addSlot) return this
        var next = this
        if (addCode) {
            val shift = phaseShiftCycles(system, signal.code)
            val phase = "L${signal.code}"
            val updated = buildList {
                addAll(observations)
                add(range)
                if (shift != null) add(phase)
                add("D${signal.code}")
                add("S${signal.code}")
            }
            val corrections = if (shift == null) {
                shifts
            } else {
                shifts + (system to (shifts[system].orEmpty() + (phase to shift)))
            }
            next = copy(types = types + (system to updated), shifts = corrections)
        }
        if (addSlot) next = next.copy(slots = slots + (signal.prn to channel))
        // 完整格式化只在写入时做一次。即使没有 GLONASS 也要留一行 0。
        val lines = next.types.values.sumOf { (it.size + TYPES_PER_LINE - 1) / TYPES_PER_LINE } +
            next.shifts.values.sumOf { it.size } + maxOf(1, (next.slots.size + SLOTS_PER_LINE - 1) / SLOTS_PER_LINE)
        return next.takeIf { lines <= DYNAMIC_LINES }
    }
}

private fun renderDynamic(d: Dynamic): List<String> {
    val lines = mutableListOf<String>()
    for (system in RINEX_SYSTEM_ORDER) {
        val types = d.types[system] ?: continue
        lines += obsTypeLines(system, types)
    }
    for (system in RINEX_SYSTEM_ORDER) {
        val shifts = d.shifts[system] ?: continue
        for ((type, shift) in shifts) lines += phaseShiftLine(system, type, shift)
    }
    lines += glonassSlotLines(d.slots)
    return lines
}

private val emptyComment = headerLine("", "COMMENT")

private fun padDynamic(lines: List<String>): String = buildString(DYNAMIC_LINES * emptyComment.length) {
    lines.forEach(::append)
    repeat(DYNAMIC_LINES - lines.size) { append(emptyComment) }
}

private val CREATED = DateTimeFormatter.ofPattern("yyyyMMdd HHmmss", Locale.ROOT)

/**
 * RINEX 3.05 观测文件写出器，见文件开头。[write] 每个历元调用一次，每次都传同一个文件（[RinexOutput]）。
 */
class RinexObsWriter(private val info: RinexInfo) {

    var stats = RinexStats()
        private set

    private var table = Dynamic(emptyMap(), emptyMap(), emptyMap())
    private var dynamicOffset = -1L
    private var dynamicText = ""
    private var lastEpochNanos: Long? = null
    private var lastSerial: Int? = null

    /** 上一个写下的历元里载波相位有效的信号（卫星号 + 观测码），判断「这一历元之前断过」。 */
    private var phaseContinuity = emptySet<String>()

    /** 写一个历元。返回是否写下了。[RinexOutput] 抛出的异常原样抛出（这时写出器的状态和文件已经写下的部分一致）。 */
    fun write(snapshot: GnssMeasurementSnapshot, out: RinexOutput): Boolean {
        val reference = snapshot.reference
        val epoch = snapshot.gpsTimeNanos
        if (reference == null || epoch == null) {
            stats = stats.copy(skippedNoClock = stats.skippedNoClock + 1)
            return false
        }
        if (lastEpochNanos?.let { epoch <= it } == true) {
            stats = stats.copy(skippedOutOfOrder = stats.skippedOutOfOrder + 1)
            return false
        }

        // 1. 每条观测量对到卫星号 + 观测码；同一颗星同一个观测码出现两次时留 C/N0 高的
        var unknownSlot = 0
        var unmapped = 0
        val best = LinkedHashMap<String, Pair<RinexSignal, GnssObservation>>()
        for (o in snapshot.observations) {
            when (val m = rinexSignalOf(o)) {
                is RinexMapping.Skip -> if (m.reason == RinexSkip.GLONASS_UNKNOWN_SLOT) unknownSlot++ else unmapped++
                is RinexMapping.Ok -> {
                    val key = m.signal.satellite + m.signal.code
                    val old = best[key]
                    if (old == null || o.cn0DbHz > old.second.cn0DbHz) best[key] = m.signal to o
                }
            }
        }

        // 2. 观测码表：需要新码时先试着加进动态区，放不下的信号不写
        var pending = table
        var noRoom = 0
        val accepted = ArrayList<Pair<RinexSignal, GnssObservation>>(best.size)
        for (item in best.values) {
            val next = pending.accept(item.first)
            if (next == null) {
                noRoom++
                continue
            }
            pending = next
            accepted += item
        }

        stats = stats.copy(
            unknownSlot = stats.unknownSlot + unknownSlot,
            unmapped = stats.unmapped + unmapped,
            noRoom = stats.noRoom + noRoom,
        )

        // 3. 每颗卫星的各格
        val clockReset = lastSerial != null && lastSerial != reference.serial
        val continuity = HashSet<String>()
        val bySat = sortedMapOf<String, MutableList<Field?>>(compareBy({ RINEX_SYSTEM_ORDER.indexOf(it[0]) }, { it }))
        for ((signal, o) in accepted) {
            // 表已定，按观测码追加时的顺序直接落格，不为每颗卫星另建一张以文字为键的表。
            val types = pending.types.getValue(signal.system)
            val cells = bySat.getOrPut(signal.satellite) { MutableList(types.size) { null } }
            val start = types.indexOf("C${signal.code}")
            val ssi = signalStrengthIndicator(o.cn0DbHz)
            val shift = phaseShiftCycles(signal.system, signal.code)
            val phase = if (shift != null) carrierPhaseCycles(o.adrMeters, o.adrState, signal.frequencyHz)?.plus(shift) else null
            val key = signal.satellite + signal.code
            if (phase != null) {
                var lli = 0
                val broken = o.adrState and (RawState.ADR_RESET or RawState.ADR_CYCLE_SLIP) != 0
                if (broken || clockReset || key !in phaseContinuity) lli = lli or 1
                val halfReported = o.adrState and RawState.ADR_HALF_CYCLE_REPORTED != 0
                val halfResolved = o.adrState and RawState.ADR_HALF_CYCLE_RESOLVED != 0
                if (halfReported && !halfResolved) lli = lli or 2
                cells[start + 1] = Field(phase, lli, ssi)
                continuity += key
            }
            // 有载波相位时信号强度指示跟着相位；只有伪距时跟着伪距（RINEX 3.05 Table A3 的说明）
            val doppler = start + if (shift == null) 1 else 2
            o.pseudorangeMeters?.let { cells[start] = Field(it, 0, if (phase == null) ssi else 0) }
            dopplerHz(o.pseudorangeRateMps, signal.frequencyHz)?.let { cells[doppler] = Field(it) }
            if (o.cn0DbHz.isFinite() && o.cn0DbHz > 0) cells[doppler + 1] = Field(o.cn0DbHz)
        }
        val lines = StringBuilder(bySat.size * 80)
        var satellites = 0
        for ((name, fields) in bySat) {
            if (fields.all { it == null }) continue
            lines.appendSatellite(name, fields)
            satellites++
        }
        if (lines.isEmpty()) {
            stats = stats.copy(skippedEmpty = stats.skippedEmpty + 1)
            return false
        }

        // 4. 头部：第一次整段写；之后观测码表变了就原地重写动态区。先改头部再写历元
        val dynamic = if (pending === table) dynamicText else padDynamic(renderDynamic(pending))
        val body = epochLine(epoch, 0, satellites) + lines
        if (dynamicOffset < 0) {
            val head = headerBefore()
            val bytes = (head + dynamic + headerAfter(epoch, snapshot.clock?.leapSecond)).toByteArray(Charsets.US_ASCII)
            val start = out.size
            out.append(bytes + body.toByteArray(Charsets.US_ASCII))
            dynamicOffset = start + head.toByteArray(Charsets.US_ASCII).size
            table = pending
            dynamicText = dynamic
        } else {
            // 动态区改了就先改头部（文件里已经有这些码了，状态也跟上）；后面写历元失败时两者仍然一致
            if (dynamic != dynamicText) out.overwrite(dynamicOffset, dynamic.toByteArray(Charsets.US_ASCII))
            table = pending
            dynamicText = dynamic
            out.append(body.toByteArray(Charsets.US_ASCII))
        }
        lastEpochNanos = epoch
        lastSerial = reference.serial
        phaseContinuity = continuity
        stats = stats.copy(epochsWritten = stats.epochsWritten + 1, lastSatellites = satellites)
        return true
    }

    private fun headerBefore(): String = buildString {
        append(headerLine(String.format(Locale.ROOT, "%9.2f", 3.05).padEnd(20) + "OBSERVATION DATA".padEnd(20) + "M", "RINEX VERSION / TYPE"))
        val created = CREATED.format(Instant.ofEpochMilli(info.createdAtEpochMillis).atZone(ZoneOffset.UTC)) + " UTC"
        append(headerLine(ascii(info.program).take(20).padEnd(20) + ascii(info.runBy).take(20).padEnd(20) + created, "PGM / RUN BY / DATE"))
        for (c in COMMENTS) append(headerLine(c, "COMMENT"))
        append(headerLine("UNKNOWN", "MARKER NAME"))
        append(headerLine("HUMAN", "MARKER TYPE"))
        append(headerLine("", "OBSERVER / AGENCY"))
        append(headerLine("".padEnd(20) + ascii(info.receiverType).take(20).padEnd(20) + ascii(info.receiverVersion).take(20), "REC # / TYPE / VERS"))
        append(headerLine("", "ANT # / TYPE"))
        append(headerLine(f14z() + f14z() + f14z(), "APPROX POSITION XYZ"))
        append(headerLine(f14z() + f14z() + f14z(), "ANTENNA: DELTA H/E/N"))
    }

    private fun f14z() = String.format(Locale.ROOT, "%14.4f", 0.0)

    private fun headerAfter(firstEpoch: Long, leapSeconds: Int?): String = buildString {
        append(headerLine("DBHZ", "SIGNAL STRENGTH UNIT"))
        append(timeOfFirstObs(firstEpoch))
        // 不知道 GLONASS 的码相偏差：按标准只写标签，各格留空
        append(headerLine("", "GLONASS COD/PHS/BIS"))
        if (leapSeconds != null) append(headerLine(String.format(Locale.ROOT, "%6d", leapSeconds), "LEAP SECONDS"))
        append(headerLine("", "END OF HEADER"))
    }

    private companion object {
        val COMMENTS = listOf(
            "Android GNSS raw measurements (GnssMeasurement API)",
            "Epochs and pseudoranges include the receiver clock offset",
            "(FullBiasNanos+BiasNanos fixed at the first epoch)",
            "Phases aligned per RINEX 3.05 Table A23, see PHASE SHIFT",
            "APPROX POSITION XYZ not recorded (written as 0)",
        )
    }
}
