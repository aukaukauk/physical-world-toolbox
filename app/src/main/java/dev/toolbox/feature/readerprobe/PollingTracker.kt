package dev.toolbox.feature.readerprobe

import dev.toolbox.core.nfc.hce.PollFrame

/** 认出来的帧名。页面按它取文案。 */
enum class FrameName {
    /** A 类寻卡（`26`）。 */
    REQA,

    /** A 类唤醒（`52`）。 */
    WUPA,

    /** B 类寻卡（`05 xx` 第三字节的唤醒位为 0）。 */
    REQB,

    /** B 类唤醒（唤醒位为 1）。 */
    WUPB,

    /** FeliCa 寻卡，带系统码。 */
    SENSF_REQ,

    /** `6A` 开头的非标准帧（苹果的 ECP 用这种）。 */
    ECP,

    /** 场打开。 */
    FIELD_ON,

    /** 场关闭。 */
    FIELD_OFF,

    /** 认不出，只显示类型和十六进制。 */
    OTHER,
}

/** 一帧认出来的样子。[systemCode] 只有 [FrameName.SENSF_REQ] 有。 */
data class FrameLabel(val name: FrameName, val systemCode: Int? = null)

/** 认帧。只认几种标准帧和苹果的 ECP 帧，其余不猜。 */
fun describe(frame: PollFrame): FrameLabel {
    val d = frame.data
    fun u(i: Int) = d[i].toInt() and 0xFF
    return when (frame.type) {
        PollFrame.TYPE_A -> when {
            d.size == 1 && u(0) == 0x26 -> FrameLabel(FrameName.REQA)
            d.size == 1 && u(0) == 0x52 -> FrameLabel(FrameName.WUPA)
            else -> FrameLabel(FrameName.OTHER)
        }
        PollFrame.TYPE_B -> when {
            d.size >= 3 && u(0) == 0x05 -> FrameLabel(if (u(2) and 0x08 != 0) FrameName.WUPB else FrameName.REQB)
            else -> FrameLabel(FrameName.OTHER)
        }
        PollFrame.TYPE_F -> when {
            // 带长度字节的写法：长度、命令 00、系统码两字节……
            d.size >= 4 && u(0) == 0x06 && u(1) == 0x00 -> FrameLabel(FrameName.SENSF_REQ, (u(2) shl 8) or u(3))
            // 不带长度字节：命令 00、系统码两字节、请求码、时隙数
            d.size >= 5 && u(0) == 0x00 -> FrameLabel(FrameName.SENSF_REQ, (u(1) shl 8) or u(2))
            else -> FrameLabel(FrameName.OTHER)
        }
        PollFrame.UNKNOWN -> if (d.isNotEmpty() && u(0) == 0x6A) FrameLabel(FrameName.ECP) else FrameLabel(FrameName.OTHER)
        PollFrame.FIELD_ON -> FrameLabel(FrameName.FIELD_ON)
        PollFrame.FIELD_OFF -> FrameLabel(FrameName.FIELD_OFF)
        else -> FrameLabel(FrameName.OTHER)
    }
}

/** 场是怎么开的。 */
enum class FieldMode {
    /** 只收到过场开、没收到过场关：读卡器一直开着场。 */
    STEADY,

    /** 收到过场关：读卡器每轮开关一次场。 */
    PULSED,
}

/** 线索。可以同时出现几条，页面按顺序取文案。 */
enum class Clue {
    ONLY_A,
    A_AND_B,
    FELICA,
    ECP,

    /** 上面几条都对不上（比如只找 B 类卡、只收到场开关）。 */
    NONE_MATCH,
}

/** 帧列表里的一行。[gapMicros] 是和上一帧的时间差，第一帧或时间戳倒退时为 null。 */
data class FrameRow(val type: Char, val label: FrameLabel, val gapMicros: Long?, val hex: String)

/**
 * 某一时刻的归纳结果。
 *
 * @param types 最近在找的卡（A、B、F 的子集，按 A、B、F 排）。
 * @param periodMicros 轮询周期；凑不够就是 null。
 * @param order 最近一个完整的轮里 A / B / F / U 第一次出现的先后；凑不出完整的一轮就是 null。
 * @param field 场的开法；连场开、场关都没收到时为 null。
 * @param gain 最近帧场强的中位数；芯片不报时为 null。
 * @param framesPerSecond 最近 3 秒里寻卡帧（A / B / F / U）每秒的个数；附近没有读卡器时为 0。
 *   帧多到留下的 [PollingTracker.MAX_FRAMES] 帧不够 3 秒时，按留下的帧实际覆盖的时长算。
 * @param quiet 收到过帧，但已经超过 1.5 秒没有新的：附近没有读卡器了。
 * @param rows 最近的帧，新的在前，最多 [PollingTracker.MAX_ROWS] 行。
 * @param total 这次开始以来一共收到的帧数。
 */
data class ProbeSummary(
    val types: List<Char> = emptyList(),
    val periodMicros: Long? = null,
    val order: List<Char>? = null,
    val field: FieldMode? = null,
    val gain: Int? = null,
    val framesPerSecond: Double = 0.0,
    val quiet: Boolean = false,
    val rows: List<FrameRow> = emptyList(),
    val total: Int = 0,
    val clues: List<Clue> = emptyList(),
) {
    val hasFrames: Boolean get() = total > 0
}

/**
 * 把一帧帧的轮询归纳成「在找哪类卡、多久一轮、场怎么开」。纯类，不线程安全：只在一个线程上用。
 *
 * 「最近」指时间戳在最新一帧之前 3 秒以内的帧。一轮的起点优先用场开帧（读卡器每轮开关一次场），
 * 场一直开着时退而用数量最多的一种寻卡帧。同一轮里同类帧发两遍的读卡器会让周期算短一半，这里不为此下结论。
 */
class PollingTracker {
    private val frames = ArrayDeque<PollFrame>()
    private var total = 0
    private var lastArrivalNanos: Long? = null

    fun add(batch: List<PollFrame>, arrivalNanos: Long) {
        if (batch.isEmpty()) return
        for (frame in batch) {
            frames.addLast(frame)
            if (frames.size > MAX_FRAMES) frames.removeFirst()
        }
        total += batch.size
        lastArrivalNanos = arrivalNanos
    }

    fun clear() {
        frames.clear()
        total = 0
        lastArrivalNanos = null
    }

    fun snapshot(nowNanos: Long): ProbeSummary {
        val last = frames.lastOrNull() ?: return ProbeSummary()
        val ref = last.timestampMicros
        val recent = frames.filter { it.timestampMicros in (ref - RECENT_MICROS)..ref }
        val types = CARD_TYPES.filter { t -> recent.any { it.type == t } }
        val starts = cycleStarts(recent)
        val quiet = lastArrivalNanos?.let { nowNanos - it > QUIET_NANOS } ?: false
        val pollCount = recent.count { it.type in POLL_TYPES }
        // 丢过帧时，3 秒窗的前面一段可能已经不在了：分母只算留下的帧覆盖到的那一段（时间戳倒退时照旧按 3 秒）
        val covered = if (total > frames.size) ref - frames.first().timestampMicros else RECENT_MICROS
        val span = covered.takeIf { it > 0 }?.coerceAtMost(RECENT_MICROS) ?: RECENT_MICROS
        val labels = recent.map(::describe)
        val clues = clues(types, labels.any { it.name == FrameName.ECP })
        return ProbeSummary(
            types = types,
            periodMicros = cyclePeriodMicros(starts.map { recent[it].timestampMicros }),
            order = roundOrder(recent, starts),
            field = when {
                recent.any { it.type == PollFrame.FIELD_OFF } -> FieldMode.PULSED
                recent.any { it.type == PollFrame.FIELD_ON } -> FieldMode.STEADY
                else -> null
            },
            gain = median(recent.map { it.gain }.filter { it >= 0 }),
            framesPerSecond = if (quiet) 0.0 else pollCount * 1_000_000.0 / span,
            quiet = quiet,
            rows = rows(),
            total = total,
            clues = clues,
        )
    }

    private fun rows(): List<FrameRow> {
        val out = ArrayList<FrameRow>(MAX_ROWS)
        var i = frames.size - 1
        while (i >= 0 && out.size < MAX_ROWS) {
            val f = frames[i]
            val gap = if (i > 0) (f.timestampMicros - frames[i - 1].timestampMicros).takeIf { it >= 0 } else null
            out += FrameRow(f.type, describe(f), gap, f.data.toHexString().uppercase())
            i--
        }
        return out
    }

    companion object {
        /** 保留的帧数。 */
        const val MAX_FRAMES = 200

        /** 列表里显示的行数。 */
        const val MAX_ROWS = 40

        /** 「最近」的时间窗：3 秒。 */
        const val RECENT_MICROS = 3_000_000L

        /** 相邻两轮起点相差超过 2 秒的不算一轮（中间断过）。 */
        const val MAX_CYCLE_MICROS = 2_000_000L

        /** 算周期最多用最后几个间隔。 */
        const val PERIOD_SAMPLES = 15

        /** 至少要几个间隔才给周期。 */
        const val MIN_PERIOD_SAMPLES = 3

        /** 超过这么久没有新的一批帧，就认为附近没有读卡器了。 */
        const val QUIET_NANOS = 1_500_000_000L

        private val CARD_TYPES = listOf(PollFrame.TYPE_A, PollFrame.TYPE_B, PollFrame.TYPE_F)
        private val POLL_TYPES = setOf(PollFrame.TYPE_A, PollFrame.TYPE_B, PollFrame.TYPE_F, PollFrame.UNKNOWN)

        /** 一轮的起点在 [recent] 里的下标。 */
        internal fun cycleStarts(recent: List<PollFrame>): List<Int> {
            val fieldOn = recent.indices.filter { recent[it].type == PollFrame.FIELD_ON }
            if (fieldOn.size >= 3) return fieldOn
            val anchor = CARD_TYPES
                .map { t -> t to recent.count { it.type == t } }
                .filter { it.second > 0 }
                // maxBy 遇到并列取第一个，正好是 A、B、F 的先后
                .maxByOrNull { it.second }
                ?.first
                ?: return emptyList()
            return recent.indices.filter { recent[it].type == anchor }
        }

        /** 相邻起点的时间差去掉 ≤ 0 和 > 2 秒的，取最后 15 个的中位数；不足 3 个时为 null。 */
        internal fun cyclePeriodMicros(startTimes: List<Long>): Long? {
            val gaps = startTimes.zipWithNext { a, b -> b - a }.filter { it in 1..MAX_CYCLE_MICROS }.takeLast(PERIOD_SAMPLES)
            if (gaps.size < MIN_PERIOD_SAMPLES) return null
            val sorted = gaps.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }

        /** 最近一个完整的轮（相邻两个起点之间，间隔合理）里寻卡帧类型第一次出现的先后。 */
        internal fun roundOrder(recent: List<PollFrame>, starts: List<Int>): List<Char>? {
            for (k in starts.size - 1 downTo 1) {
                val from = starts[k - 1]
                val to = starts[k]
                val gap = recent[to].timestampMicros - recent[from].timestampMicros
                if (gap !in 1..MAX_CYCLE_MICROS) continue
                val order = (from until to).map { recent[it].type }.filter { it in POLL_TYPES }.distinct()
                return order.ifEmpty { null }
            }
            return null
        }

        internal fun clues(types: List<Char>, ecp: Boolean): List<Clue> {
            val a = PollFrame.TYPE_A in types
            val b = PollFrame.TYPE_B in types
            val f = PollFrame.TYPE_F in types
            val out = mutableListOf<Clue>()
            if (a && !b && !f) out += Clue.ONLY_A
            if (a && b && !f) out += Clue.A_AND_B
            if (f) out += Clue.FELICA
            if (ecp) out += Clue.ECP
            if (out.isEmpty()) out += Clue.NONE_MATCH
            return out
        }

        internal fun median(values: List<Int>): Int? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }
    }
}
