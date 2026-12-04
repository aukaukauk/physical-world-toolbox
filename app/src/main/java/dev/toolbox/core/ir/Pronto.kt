package dev.toolbox.core.ir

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
    require(words.size >= 4) { "Pronto 头部应有四个十六进制字" }
    val values = words.mapIndexed { index, word ->
        require(wordPattern.matches(word)) { "Pronto 第 ${index + 1} 个字应为四位十六进制数" }
        word.toInt(16)
    }
    require(values[0] == 0) { "只支持 0000 调制学习码" }
    require(values[1] != 0) { "Pronto 载波分频值必须大于零" }
    val count = 2 * (values[2] + values[3])
    require(count != 0) { "Pronto 首次段和重复段均为空" }
    require(values.size - 4 == count) { "Pronto 头部声明 $count 段时长，实际为 ${values.size - 4} 段" }
    val period = PRONTO_TICK_US * values[1]
    val durations = IntArray(count) { i ->
        val micros = (values[i + 4] * period).roundToInt()
        require(micros > 0) { "Pronto 第 ${i + 5} 个字的时长不足一微秒" }
        micros
    }
    return IrPattern((1_000_000.0 / period).roundToInt(), durations)
}

/**
 * 导出 0000 学习码，所有时长放入首次段。以量化后的载波周期取整，最短为一个周期。
 * 末段为亮时补一个周期静默，凑成 Pronto 需要的完整脉冲对。
 */
fun IrPattern.toPronto(): String {
    require(carrierHz > 0) { "载波频率必须大于零" }
    require(timingsMicros.isNotEmpty()) { "不能导出空脉冲序列" }
    val divider = (1_000_000.0 / (carrierHz * PRONTO_TICK_US)).roundToInt()
    require(divider in 1..0xffff) { "载波频率超出 Pronto 分频范围" }
    val pairs = (timingsMicros.size.toLong() + 1) / 2
    require(pairs <= 0xffff) { "脉冲对数量超过 Pronto 单段上限" }
    val period = divider * PRONTO_TICK_US
    val words = mutableListOf(0, divider, pairs.toInt(), 0)
    timingsMicros.forEachIndexed { index, micros ->
        require(micros > 0) { "第 ${index + 1} 段时长必须大于零" }
        val cycles = (micros / period).roundToInt().coerceAtLeast(1)
        require(cycles <= 0xffff) { "第 ${index + 1} 段超过 Pronto 单字的时长范围" }
        words.add(cycles)
    }
    if (timingsMicros.size % 2 != 0) words.add(1)
    return words.joinToString(" ") { "%04X".format(Locale.ROOT, it) }
}
