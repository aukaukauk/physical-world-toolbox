package dev.toolbox.core.ir

import dev.toolbox.core.tr

/** 载波频率（Hz）与亮、灭交替的时长（微秒）。首段为亮，末段可以为灭。 */
data class IrPattern(val carrierHz: Int, val timingsMicros: IntArray) {
    val totalMicros: Long get() = timingsMicros.sumOf { it.toLong() }

    /** 检查常用消费红外的 20～60 kHz 频段和 Android 单次发射小于两秒的限制。 */
    fun validate(): List<String> = buildList {
        if (carrierHz !in 20_000..60_000) add(tr("载波频率应为 20–60 kHz", "carrier frequency must be 20–60 kHz"))
        if (timingsMicros.isEmpty()) add(tr("脉冲序列为空", "empty pulse sequence"))
        if (timingsMicros.any { it <= 0 }) add(tr("每段时长须大于零", "every duration must be above zero"))
        if (totalMicros >= 2_000_000L) add(tr("总时长须小于 2 秒", "total duration must be under 2 s"))
    }

    override fun equals(other: Any?): Boolean =
        other is IrPattern && carrierHz == other.carrierHz && timingsMicros.contentEquals(other.timingsMicros)

    override fun hashCode(): Int = 31 * carrierHz + timingsMicros.contentHashCode()
}
