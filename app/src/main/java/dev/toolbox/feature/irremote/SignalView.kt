package dev.toolbox.feature.irremote

import dev.toolbox.core.fixed
import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import java.util.Locale

// 主读数区里的信号图：第一帧的亮灭条、底下按协议分好的段（前导、地址、反码、命令……）和各段的值。纯函数，单元测试覆盖。

/** 两段亮之间灭这么久（微秒）以上，算下一帧：NEC 帧尾、索尼三帧之间都远超这个，帧内最长的灭是 NEC 前导的 4.5 ms。 */
const val FRAME_GAP_MICROS = 10_000

/** 一段的含义。屏幕上的字在界面层按它取。 */
enum class SegmentKind { LEADER, START, TOGGLE, ADDRESS, ADDRESS_LOW, ADDRESS_HIGH, ADDRESS_INVERSE, EXTENDED, COMMAND, COMMAND_INVERSE, DATA }

/**
 * 信号图底下的一段：从第一帧开头算起的 [startMicros] 到 [endMicros]。
 *
 * @property value 这一段的值（地址、命令……）；前导、起始位、翻转位为 null。
 */
data class WaveSegment(val kind: SegmentKind, val startMicros: Long, val endMicros: Long, val value: Int? = null)

/**
 * 画一个信号要的东西。
 *
 * @property pattern 要发的完整波形。
 * @property frameEnd 第一帧在 [IrPattern.timingsMicros] 里的结束下标（不含），停在第一帧最后一段亮之后。
 * @property frameMicros 第一帧从第一段亮开始到最后一段亮结束的时长。
 * @property marks 第一帧里亮了几次。
 * @property frames 一共几帧（索尼一次发三帧）。
 * @property segments 第一帧按协议分的段；原始码、Pronto 为空。
 */
data class SignalView(
    val pattern: IrPattern,
    val frameEnd: Int,
    val frameMicros: Long,
    val marks: Int,
    val frames: Int,
    val segments: List<WaveSegment>,
) {
    /** 各段的值连成一行十六进制：「04 FB 08 F7」。没有分段时为 null。 */
    val valuesText: String?
        get() = segments.mapNotNull { it.value }.takeIf { it.isNotEmpty() }?.joinToString(" ") { hex(it) }
}

/** 两位起、大写的十六进制：「04」「1F3」。 */
fun hex(value: Int): String = "%02X".format(Locale.ROOT, value)

/** 「67.8 ms」里的数：一位小数。 */
fun formatFrameMillis(micros: Long): String = fixed(micros / 1000.0, 1)

/** 波形加上分段，算出第一帧有多长。[segments] 超出第一帧的部分截掉。 */
fun signalView(pattern: IrPattern, segments: List<WaveSegment> = emptyList()): SignalView {
    val t = pattern.timingsMicros
    // 第一帧停在第一段长灭之前；没有长灭时停在最后一段亮之后
    var end = t.size
    var frames = 1
    var i = 1
    while (i < t.size) {
        if (t[i] >= FRAME_GAP_MICROS) {
            if (end == t.size) end = i
            if (i + 1 < t.size) frames++
        }
        i += 2
    }
    if (end == t.size && end % 2 == 0) end-- // 最后一段是灭
    end = end.coerceAtLeast(0)
    var micros = 0L
    for (k in 0 until end) micros += t[k]
    val clipped = segments.mapNotNull { s ->
        if (s.startMicros >= micros) null else s.copy(endMicros = minOf(s.endMicros, micros))
    }
    return SignalView(pattern, end, micros, (end + 1) / 2, frames, clipped)
}

/** 自带编码器的协议：按协议分段。[pattern] 必须是 [code] 编出来的。 */
fun codeView(code: IrCode, pattern: IrPattern): SignalView = signalView(pattern, codeSegments(code, pattern))

/** 一种协议的分段。脉冲间隔编码（NEC 系列、索尼）按亮灭对数数，曼彻斯特编码（RC5、RC6）每位等长，直接按时长算。 */
fun codeSegments(code: IrCode, pattern: IrPattern): List<WaveSegment> {
    val a = code.address
    val c = code.command
    return when (code.protocol) {
        IrProtocol.NEC -> pairSegments(
            pattern,
            listOf(
                Part(SegmentKind.LEADER, null, 1),
                Part(SegmentKind.ADDRESS, a, 8),
                Part(SegmentKind.ADDRESS_INVERSE, a.inv() and 0xFF, 8),
                Part(SegmentKind.COMMAND, c, 8),
                Part(SegmentKind.COMMAND_INVERSE, c.inv() and 0xFF, 8),
            ),
        )
        IrProtocol.NEC_EXTENDED -> pairSegments(
            pattern,
            listOf(
                Part(SegmentKind.LEADER, null, 1),
                Part(SegmentKind.ADDRESS_LOW, a and 0xFF, 8),
                Part(SegmentKind.ADDRESS_HIGH, a ushr 8, 8),
                Part(SegmentKind.COMMAND, c, 8),
                Part(SegmentKind.COMMAND_INVERSE, c.inv() and 0xFF, 8),
            ),
        )
        IrProtocol.SAMSUNG32 -> pairSegments(
            pattern,
            listOf(
                Part(SegmentKind.LEADER, null, 1),
                Part(SegmentKind.ADDRESS, a, 8),
                Part(SegmentKind.ADDRESS, a, 8),
                Part(SegmentKind.COMMAND, c, 8),
                Part(SegmentKind.COMMAND_INVERSE, c.inv() and 0xFF, 8),
            ),
        )
        // 索尼先发 7 位命令再发地址；20 位的地址低 5 位是设备号，高 8 位是扩展
        IrProtocol.SONY12, IrProtocol.SONY15 -> pairSegments(
            pattern,
            listOf(
                Part(SegmentKind.LEADER, null, 1),
                Part(SegmentKind.COMMAND, c, 7),
                Part(SegmentKind.ADDRESS, a, if (code.protocol == IrProtocol.SONY12) 5 else 8),
            ),
        )
        IrProtocol.SONY20 -> pairSegments(
            pattern,
            listOf(
                Part(SegmentKind.LEADER, null, 1),
                Part(SegmentKind.COMMAND, c, 7),
                Part(SegmentKind.ADDRESS, a and 0x1F, 5),
                Part(SegmentKind.EXTENDED, a ushr 5, 8),
            ),
        )
        // RC5：每位 1778 µs，第一个起始位只发后半位；起始 = 起始位后半 + 场位（命令的第 7 位反着编在这里）
        IrProtocol.RC5 -> timedSegments(
            listOf(
                SegmentKind.START to null to 889 + 1_778,
                SegmentKind.TOGGLE to null to 1_778,
                SegmentKind.ADDRESS to a to 5 * 1_778,
                SegmentKind.COMMAND to c to 6 * 1_778,
            ),
        )
        // RC6 模式 0：前导 2664 亮 + 888 灭，起始位和 3 位模式各 888，翻转位 1776，地址、命令各 8 位
        IrProtocol.RC6_MODE0 -> timedSegments(
            listOf(
                SegmentKind.LEADER to null to 2_664 + 888,
                SegmentKind.START to null to 4 * 888,
                SegmentKind.TOGGLE to null to 1_776,
                SegmentKind.ADDRESS to a to 8 * 888,
                SegmentKind.COMMAND to c to 8 * 888,
            ),
        )
    }
}

/** 一段占几个亮灭对。 */
private data class Part(val kind: SegmentKind, val value: Int?, val pairs: Int)

/** 按亮灭对数切段：第 n 对是第 2n、2n+1 两个时长。 */
private fun pairSegments(pattern: IrPattern, parts: List<Part>): List<WaveSegment> {
    val t = pattern.timingsMicros
    var index = 0
    var at = 0L
    return parts.map { part ->
        val start = at
        repeat(2 * part.pairs) {
            if (index < t.size) at += t[index]
            index++
        }
        WaveSegment(part.kind, start, at, part.value)
    }
}

/** 按时长切段。 */
private fun timedSegments(parts: List<Pair<Pair<SegmentKind, Int?>, Int>>): List<WaveSegment> {
    var at = 0L
    return parts.map { (head, micros) ->
        val start = at
        at += micros
        WaveSegment(head.first, start, at, head.second)
    }
}

/**
 * 码库里那几种脉冲间隔编码（Kaseikyo、RCA、Pioneer……）：前导一对，之后每 8 位一段，值是这 8 位（从低位起）。
 * 最后一段可能不满 8 位。
 */
fun byteSegments(pattern: IrPattern, data: Long, bits: Int): List<WaveSegment> {
    val parts = mutableListOf(Part(SegmentKind.LEADER, null, 1))
    var bit = 0
    while (bit < bits) {
        val n = minOf(8, bits - bit)
        parts += Part(SegmentKind.DATA, ((data ushr bit) and ((1L shl n) - 1)).toInt(), n)
        bit += n
    }
    return pairSegments(pattern, parts)
}
