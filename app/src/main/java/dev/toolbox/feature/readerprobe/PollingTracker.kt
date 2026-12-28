package dev.toolbox.feature.readerprobe

import dev.toolbox.core.nfc.hce.PollFrame
import dev.toolbox.feature.nfc.hexPreview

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

/** 按在找的卡猜的读卡器种类。 */
enum class ReaderGuess {
    /** 只找 A 类卡：门禁、公交闸机。 */
    ACCESS,

    /** 找 A 和 B：银行卡的刷卡机。 */
    PAYMENT,

    /** 还找 FeliCa：手机、通用读卡器。 */
    UNIVERSAL,
}

/** 收到的一种帧。[hex] 是空格分隔的十六进制，没有数据时为空串。 */
data class FrameKind(val type: Char, val label: FrameLabel, val hex: String)

/**
 * 某一时刻的归纳结果。
 *
 * @param types 最近在找的卡（A、B、F 的子集，按 A、B、F 排）。
 * @param periodMicros 轮询周期；凑不够就是 null。
 * @param gain 最近帧场强的中位数；芯片不报时为 null。
 * @param quiet 收到过帧，但已经超过 1.5 秒没有新的：附近没有读卡器了。
 * @param kinds 最近收到的每一种寻卡帧，按 A、B、F、其余排，最多 [PollingTracker.MAX_KINDS] 种。
 * @param total 这次开始以来一共收到的帧数。
 * @param guess 可能是哪种读卡器；周期还没算出来（帧太少，可能还没听全一轮）或没有对得上的时为 null。
 */
data class ProbeSummary(
    val types: List<Char> = emptyList(),
    val periodMicros: Long? = null,
    val gain: Int? = null,
    val quiet: Boolean = false,
    val kinds: List<FrameKind> = emptyList(),
    val total: Int = 0,
    val guess: ReaderGuess? = null,
) {
    val hasFrames: Boolean get() = total > 0
}

/**
 * 把一帧帧的轮询归纳成「在找哪类卡、多久一轮」。纯类，不线程安全：只在一个线程上用。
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
        val period = cyclePeriodMicros(cycleStarts(recent).map { recent[it].timestampMicros })
        return ProbeSummary(
            types = types,
            periodMicros = period,
            gain = median(recent.map { it.gain }.filter { it >= 0 }),
            quiet = lastArrivalNanos?.let { nowNanos - it > QUIET_NANOS } ?: false,
            kinds = kinds(recent),
            total = total,
            guess = if (period != null) guess(types) else null,
        )
    }

    companion object {
        /** 保留的帧数。 */
        const val MAX_FRAMES = 200

        /** 最多列几种帧。 */
        const val MAX_KINDS = 8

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
        private val POLL_TYPES = listOf(PollFrame.TYPE_A, PollFrame.TYPE_B, PollFrame.TYPE_F, PollFrame.UNKNOWN)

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

        /** 每一种寻卡帧留一个，顺序固定，免得列表跟着轮询来回换位置。场开关不是寻卡帧，不列。 */
        internal fun kinds(recent: List<PollFrame>): List<FrameKind> {
            // 读卡器每轮发的都是那几种帧，3 秒里的一百多帧大多一模一样：先按内容去重，只给剩下的几种转文字
            val unique = ArrayList<PollFrame>()
            for (frame in recent) {
                if (frame.type in POLL_TYPES && unique.none { it.type == frame.type && it.data.contentEquals(frame.data) }) unique += frame
            }
            return unique
                .map { FrameKind(it.type, describe(it), hexPreview(it.data)) }
                // 很长的帧只写前面几个字节，后面不同的几帧写出来可能还是一样
                .distinct()
                .sortedWith(compareBy({ POLL_TYPES.indexOf(it.type) }, { it.hex }))
                .take(MAX_KINDS)
        }

        internal fun guess(types: List<Char>): ReaderGuess? = when {
            PollFrame.TYPE_F in types -> ReaderGuess.UNIVERSAL
            PollFrame.TYPE_A !in types -> null
            PollFrame.TYPE_B in types -> ReaderGuess.PAYMENT
            else -> ReaderGuess.ACCESS
        }

        internal fun median(values: List<Int>): Int? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }
    }
}
