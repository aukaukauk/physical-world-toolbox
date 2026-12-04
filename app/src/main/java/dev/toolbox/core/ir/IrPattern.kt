package dev.toolbox.core.ir

/** 载波频率（Hz）与亮、灭交替的时长（微秒）。首段为亮，末段可以为灭。 */
data class IrPattern(val carrierHz: Int, val timingsMicros: IntArray) {
    val totalMicros: Long get() = timingsMicros.sumOf { it.toLong() }

    /** 检查常用消费红外的 20～60 kHz 频段和 Android 单次发射小于两秒的限制。 */
    fun validate(): List<String> = buildList {
        if (carrierHz !in 20_000..60_000) add("载波频率应在 20～60 kHz 范围内")
        if (timingsMicros.isEmpty()) add("脉冲序列为空")
        if (timingsMicros.any { it <= 0 }) add("每段时长必须大于零")
        if (totalMicros >= 2_000_000L) add("单次发射总时长必须小于两秒")
    }

    override fun equals(other: Any?): Boolean =
        other is IrPattern && carrierHz == other.carrierHz && timingsMicros.contentEquals(other.timingsMicros)

    override fun hashCode(): Int = 31 * carrierHz + timingsMicros.contentHashCode()
}
