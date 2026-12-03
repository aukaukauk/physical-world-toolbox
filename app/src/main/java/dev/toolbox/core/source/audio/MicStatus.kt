package dev.toolbox.core.source.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest

/** 麦克风为什么停了。 */
enum class MicFailure {
    /** 所有音源都打不开：被别的 app（通话、带麦克风的录屏）占用、机型不支持，或没有权限。 */
    OPEN_FAILED,

    /** 录音中途出错（例如音频服务重启，`read` 返回 `ERROR_DEAD_OBJECT`），数据断了。 */
    STREAM_ERROR,
}

/**
 * 麦克风数据源当前的状态，随 [MicrophoneSource.status] 更新。页面靠它区分「正在测」「还没开」「坏了」，
 * 不要只看读数流有没有新帧：流断了以后 replay 里还留着最后一帧。
 */
sealed interface MicStatus {
    /** 没人订阅、app 在后台，或者还没开过。 */
    data object Idle : MicStatus

    /** 正在打开。 */
    data object Opening : MicStatus

    /**
     * 正在录音。
     *
     * @property source 实际打开成功的音源（不是预计值）。
     * @property sourceName 音源的中文名，如「未处理」「语音识别」。
     */
    data class Running(val source: MicAudioSource, val sampleRateHz: Int, val sourceName: String) : MicStatus

    /** 打不开或中途断了。调用 [MicrophoneSource.retry] 重新打开。 */
    data class Failed(val reason: MicFailure) : MicStatus
}

/**
 * 可以「重来」的上游：[attempts] 每变一次，就丢掉当前这一次的 [session]、重新开一次。
 *
 * [session] 自己结束（打不开、中途出错）时，外层流 **不结束**，只是暂时不出数据，等下一次 [attempts] 变化。
 * 这样它外面的 `shareWhileForeground` 不会因为上游提前结束而卡住：已有的订阅者不用退出页面再回来，
 * 点「重试」就能接着收到新数据。其他数据源不经过这里，行为不变。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <R> restartable(attempts: StateFlow<Int>, session: () -> Flow<R>): Flow<R> =
    attempts.flatMapLatest { session() }
