package dev.toolbox.feature.audiocheck

import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.sound.StreamGapDetector

/** 测到哪一步。 */
enum class CheckStatus { IDLE, MEASURING, DONE, NOT_HEARD }

/** 上一次没测成（或测成了但要补一句）的原因，写在主读数下面那一行。 */
sealed interface CheckNote {
    /** 录音里没找到扫频。 */
    data object NotHeard : CheckNote

    /** 点开始时媒体音量是 0，没有开始测。 */
    data object VolumeZero : CheckNote

    /** 测量中声音改从耳机、蓝牙出去了，中止。 */
    data class RouteChanged(val route: OutputRoute) : CheckNote

    /** 录音断了一下（断档、采样率变了），中止。 */
    data object Gap : CheckNote
}

/**
 * 测频响的过程和结果（不含硬件信息）。状态转换写成纯函数，ViewModel 只做接线；单元测试覆盖。
 *
 * @property result 最近一次测成的结果，可能是以前存下来的。没测成（没录到、中止）时保留上一次的。
 * @property failure 麦克风打不开或中途断了：主读数区换成出错面板。
 * @property restored 存着的结果读完了（有没有都算）；之前还不知道测没测过，页面上不写「还没测过」。
 * @property stopReason 声音那一路不是这边要停的原因（被抢焦点、打不开）。
 */
data class CheckMeasure(
    val measuring: Boolean = false,
    val result: ResponseResult? = null,
    val note: CheckNote? = null,
    val failure: MicFailure? = null,
    val stopReason: StopReason? = null,
    val restored: Boolean = true,
) {
    val status: CheckStatus
        get() = when {
            measuring -> CheckStatus.MEASURING
            note == CheckNote.NotHeard || note == CheckNote.VolumeZero -> CheckStatus.NOT_HEARD
            result != null -> CheckStatus.DONE
            else -> CheckStatus.IDLE
        }

    /** 读完了存着的结果。这期间已经测出新的就用新的。 */
    fun restored(saved: ResponseResult?): CheckMeasure = copy(result = result ?: saved, restored = true)

    /** 开始测：上一次的说明、出错、停止原因都清掉；曲线保留到出新结果。 */
    fun started(): CheckMeasure = copy(measuring = true, note = null, failure = null, stopReason = null)

    /** 收满、算完。 */
    fun finished(outcome: ResponseOutcome): CheckMeasure = when (outcome) {
        is ResponseOutcome.Measured -> copy(measuring = false, result = outcome.result, note = null)
        ResponseOutcome.NotHeard -> copy(measuring = false, note = CheckNote.NotHeard)
    }

    /** 点开始时媒体音量是 0：不开始测。 */
    fun volumeZero(): CheckMeasure =
        copy(measuring = false, note = CheckNote.VolumeZero, failure = null, stopReason = null)

    /** 测量中声音改从外接设备出去了。 */
    fun routeChanged(route: OutputRoute): CheckMeasure = copy(measuring = false, note = CheckNote.RouteChanged(route))

    /** 录音断档。 */
    fun gap(): CheckMeasure = copy(measuring = false, note = CheckNote.Gap)

    /** 麦克风打不开或断了。 */
    fun micFailed(reason: MicFailure): CheckMeasure = copy(measuring = false, failure = reason)

    /** 声音那一路自己停了（被抢焦点、打不开）。 */
    fun outputStopped(reason: StopReason): CheckMeasure = copy(measuring = false, stopReason = reason)

    /** 用户点了停止、离开页面、权限被收回。 */
    fun stopped(): CheckMeasure = copy(measuring = false)
}

/** 收到一帧录音之后接着怎么办。 */
enum class SessionStep { CONTINUE, GAP, DONE }

/**
 * 一次测频响的录音处理：第一帧到了按它的采样率建 [ResponseAnalyzer]，之后每帧先查断档（[StreamGapDetector]）。
 * 采样率中途变了也当断档。纯计算，在计算线程上一次一个调用。
 */
class MeasureSession {
    private var analyzer: ResponseAnalyzer? = null
    private val gaps = StreamGapDetector()

    fun push(samples: FloatArray, sampleRate: Int, timestampNanos: Long): SessionStep {
        val a = analyzer ?: ResponseAnalyzer(sampleRate).also { analyzer = it }
        if (a.sampleRate != sampleRate) return SessionStep.GAP
        if (!gaps.accept(timestampNanos, samples.size, sampleRate)) return SessionStep.GAP
        a.push(samples)
        return if (a.done) SessionStep.DONE else SessionStep.CONTINUE
    }

    /** 还没收到过录音时为「没录到」。 */
    fun finish(): ResponseOutcome = analyzer?.finish() ?: ResponseOutcome.NotHeard
}
