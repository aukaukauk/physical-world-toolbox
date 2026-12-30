package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import java.util.Locale

// 主读数区里的信号图：第一帧的亮灭条，和按协议分好的各段的值（地址、反码、命令……）。纯函数，单元测试覆盖。

/** 两段亮之间灭这么久（微秒）以上，算下一帧：NEC 帧尾、索尼三帧之间都远超这个，帧内最长的灭是 NEC 前导的 4.5 ms。 */
private const val FRAME_GAP_MICROS = 10_000

/**
 * 画一个信号要的东西。
 *
 * @property pattern 要发的完整波形。
 * @property frameEnd 第一帧在 [IrPattern.timingsMicros] 里的结束下标（不含），停在第一帧最后一段亮之后。
 * @property frameMicros 第一帧从第一段亮开始到最后一段亮结束的时长。
 * @property values 第一帧里各段的值，按发的顺序；原始码、Pronto 为空。
 */
data class SignalView(
    val pattern: IrPattern,
    val frameEnd: Int,
    val frameMicros: Long,
    val values: List<Int>,
) {
    /** 各段的值连成一行十六进制：「04 FB 08 F7」。没有分段时为 null。 */
    val valuesText: String?
        get() = values.takeIf { it.isNotEmpty() }?.joinToString(" ") { "%02X".format(Locale.ROOT, it) }
}

/** 波形加上各段的值，算出第一帧有多长。 */
fun signalView(pattern: IrPattern, values: List<Int> = emptyList()): SignalView {
    val t = pattern.timingsMicros
    // 第一帧停在第一段长灭之前；没有长灭时停在最后一段亮之后。下标是单数的是灭
    val end = t.indices.firstOrNull { it % 2 == 1 && t[it] >= FRAME_GAP_MICROS }
        ?: if (t.isNotEmpty() && t.size % 2 == 0) t.size - 1 else t.size
    return SignalView(pattern, end, (0 until end).sumOf { t[it].toLong() }, values)
}

/** 自带编码器的协议：各段的值按发的顺序排。[pattern] 必须是 [code] 编出来的。 */
fun codeView(code: IrCode, pattern: IrPattern): SignalView {
    val a = code.address
    val c = code.command
    val values = when (code.protocol) {
        IrProtocol.NEC -> listOf(a, a.inv() and 0xFF, c, c.inv() and 0xFF)
        IrProtocol.NEC_EXTENDED -> listOf(a and 0xFF, a ushr 8, c, c.inv() and 0xFF)
        IrProtocol.SAMSUNG32 -> listOf(a, a, c, c.inv() and 0xFF)
        // 索尼先发 7 位命令再发地址；20 位的地址低 5 位是设备号，高 8 位是扩展
        IrProtocol.SONY12, IrProtocol.SONY15 -> listOf(c, a)
        IrProtocol.SONY20 -> listOf(c, a and 0x1F, a ushr 5)
        IrProtocol.RC5, IrProtocol.RC6_MODE0 -> listOf(a, c)
    }
    return signalView(pattern, values)
}

/** 码库里那几种脉冲间隔编码（Kaseikyo、RCA、Pioneer……）：从低位起每 8 位一段，最后一段可能不满 8 位。 */
fun byteValues(data: Long, bits: Int): List<Int> = (0 until bits step 8).map { bit ->
    ((data ushr bit) and ((1L shl minOf(8, bits - bit)) - 1)).toInt()
}
