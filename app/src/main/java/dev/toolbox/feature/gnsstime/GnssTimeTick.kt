package dev.toolbox.feature.gnsstime

import dev.toolbox.core.audio.AudioOutputState

/** 处理完一个事件后嘀声要做的事。 */
enum class TickAction { NONE, RETIME, STOP }

/** 嘀声的接线逻辑（纯函数）：ViewModel 只照着执行，单元测试覆盖。 */
object GnssTimeTick {

    /**
     * 订阅里每处理完一个事件调用一次。
     *
     * 嘀声只跟「已对上」而且芯片配对过的历元走：只有它们更新排嘀声的锚点。没配对的历元晚了回调延迟，
     * 既不拿来重排，也不算续上了卫星时间。
     *
     * @param ticking 嘀声正在打开或正在出声。
     * @param pairedEpoch 这个事件是「已对上」而且配对过的历元。
     * @param timerTick 这个事件是每秒一次的刷新。
     * @param hasPlan 嘀声已经排过整秒。
     * @param lastPairedNanos 最近一个已对上而且配对过的历元在什么时刻收到（开机时钟）。
     */
    fun step(
        ticking: Boolean,
        pairedEpoch: Boolean,
        timerTick: Boolean,
        hasPlan: Boolean,
        lastPairedNanos: Long?,
        nowNanos: Long,
    ): TickAction = when {
        !ticking -> TickAction.NONE
        GnssTimeMath.tickExpired(lastPairedNanos, nowNanos) -> TickAction.STOP
        // 每个配对过的已对上历元都重排；每秒的刷新只在还没排过时补排（音频时钟刚有时）
        pairedEpoch || (timerTick && !hasPlan) -> TickAction.RETIME
        else -> TickAction.NONE
    }

    /** 正在出声而实际路由是外接设备（途中插了耳机、连了蓝牙）：它们的延迟让嘀声对不准，该停。 */
    fun stopForRoute(state: AudioOutputState): Boolean = state is AudioOutputState.Playing && state.route.external
}
