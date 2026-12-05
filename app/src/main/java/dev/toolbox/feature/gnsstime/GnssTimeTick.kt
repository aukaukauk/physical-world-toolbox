package dev.toolbox.feature.gnsstime

import dev.toolbox.core.audio.AudioOutputState

/** 嘀声为什么被页面自己停了；用户再开始、或离开定位时清掉。 */
enum class AutoStop {
    /** 太久没有已对上的卫星时间。 */
    EXPIRED,

    /** 声音改走了耳机、蓝牙或别的外接设备：它们的延迟让嘀声对不准。 */
    EXTERNAL,
}

/** 处理完一个事件后嘀声要做的事。 */
enum class TickAction { NONE, RETIME, STOP }

/** [TickAction] 加上处理完之后的 [AutoStop] 标志。 */
data class TickStep(val action: TickAction, val autoStop: AutoStop?)

/** 嘀声的接线逻辑（纯函数）：ViewModel 只照着执行，单元测试覆盖。 */
object GnssTimeTick {

    /**
     * 订阅里每处理完一个事件调用一次。
     *
     * @param ticking 嘀声正在打开或正在出声。
     * @param lockedEpoch 这个事件是「已对上」的历元。
     * @param timerTick 这个事件是每秒一次的刷新。
     * @param hasPlan 嘀声已经排过整秒。
     * @param lastLockedNanos 最近一次已对上的时刻（开机时钟）。
     */
    fun step(
        ticking: Boolean,
        lockedEpoch: Boolean,
        timerTick: Boolean,
        hasPlan: Boolean,
        lastLockedNanos: Long?,
        nowNanos: Long,
        autoStop: AutoStop?,
    ): TickStep = when {
        // 没在放：重新对上卫星时间后，「卫星时间丢了，嘀声已停」就不再成立
        !ticking -> TickStep(TickAction.NONE, if (lockedEpoch && autoStop == AutoStop.EXPIRED) null else autoStop)
        GnssTimeMath.tickExpired(lastLockedNanos, nowNanos) -> TickStep(TickAction.STOP, AutoStop.EXPIRED)
        // 每个已对上的历元都重排；每秒的刷新只在还没排过时补排（音频时钟刚有时）
        lockedEpoch || (timerTick && !hasPlan) -> TickStep(TickAction.RETIME, autoStop)
        else -> TickStep(TickAction.NONE, autoStop)
    }

    /** 正在出声而实际路由是外接设备（途中插了耳机、连了蓝牙）：该停。 */
    fun stopForRoute(state: AudioOutputState): Boolean = state is AudioOutputState.Playing && state.route.external
}
