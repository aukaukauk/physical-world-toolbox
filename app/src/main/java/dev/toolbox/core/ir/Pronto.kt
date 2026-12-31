package dev.toolbox.core.ir

import dev.toolbox.core.tr
import java.util.Locale
import kotlin.math.roundToInt

// Pronto 学习码以约 0.241246 微秒为时基，其余时长用完整载波周期表示。
private const val PRONTO_TICK_US = 0.241246
private val wordPattern = Regex("[0-9A-Fa-f]{4}")

/**
 * 读取 0000 调制学习码。头部的两段脉冲对数分别属于首次和长按；展开时每段各取一次。
 * 频率和时长按最接近的整数 Hz、µs 取整。参见 [Pronto 学习码格式](https://www.hifi-remote.com/infrared/IR-PWM.shtml)。
 */
fun parsePronto(text: String): IrPattern {
    val words = text.trim().split(Regex("[\\s\\p{Z}]+"))
    require(words.size >= 4) { tr("头部应为四个十六进制字", "the header must be four hex words") }
    val values = words.mapIndexed { index, word ->
        require(wordPattern.matches(word)) { tr("第 ${index + 1} 个字应为四位十六进制数", "word ${index + 1} must be four hex digits") }
        word.toInt(16)
    }
    require(values[0] == 0) { tr("仅支持 0000 开头的学习码", "only learned codes starting with 0000 are supported") }
    require(values[1] != 0) { tr("载波分频值须大于零", "the carrier divider must be above zero") }
    val count = 2 * (values[2] + values[3])
    require(count != 0) { tr("没有脉冲数据", "no pulse data") }
    require(values.size - 4 == count) { tr("头部声明 $count 段，实际 ${values.size - 4} 段", "header declares $count durations, found ${values.size - 4}") }
    val period = PRONTO_TICK_US * values[1]
    val durations = IntArray(count) { i ->
        val micros = (values[i + 4] * period).roundToInt()
        require(micros > 0) { tr("第 ${i + 5} 个字的时长不足 1 微秒", "word ${i + 5} is shorter than 1 microsecond") }
        micros
    }
    return IrPattern((1_000_000.0 / period).roundToInt(), durations)
}

/**
 * 导出 0000 学习码，所有时长放入首次段。以量化后的载波周期取整，最短为一个周期。
 * 末段为亮时补一个周期静默，凑成 Pronto 需要的完整脉冲对。
 */
fun IrPattern.toPronto(): String {
    require(carrierHz > 0) { tr("载波频率必须大于零", "the carrier frequency must be above zero") }
    require(timingsMicros.isNotEmpty()) { tr("不能导出空脉冲序列", "cannot export an empty pulse sequence") }
    val divider = (1_000_000.0 / (carrierHz * PRONTO_TICK_US)).roundToInt()
    require(divider in 1..0xffff) { tr("载波频率超出 Pronto 分频范围", "carrier frequency outside the Pronto divider range") }
    val pairs = (timingsMicros.size.toLong() + 1) / 2
    require(pairs <= 0xffff) { tr("脉冲对数量超过 Pronto 单段上限", "too many pulse pairs for one Pronto sequence") }
    val period = divider * PRONTO_TICK_US
    val words = mutableListOf(0, divider, pairs.toInt(), 0)
    timingsMicros.forEachIndexed { index, micros ->
        require(micros > 0) { tr("第 ${index + 1} 段时长必须大于零", "duration ${index + 1} must be above zero") }
        val cycles = (micros / period).roundToInt().coerceAtLeast(1)
        require(cycles <= 0xffff) { tr("第 ${index + 1} 段超过 Pronto 单字的时长范围", "duration ${index + 1} exceeds the range of one Pronto word") }
        words.add(cycles)
    }
    if (timingsMicros.size % 2 != 0) words.add(1)
    return words.joinToString(" ") { "%04X".format(Locale.ROOT, it) }
}
