package dev.toolbox.feature.uwb

import androidx.core.uwb.RangingParameters
import androidx.core.uwb.RangingPosition
import androidx.core.uwb.RangingResult
import androidx.core.uwb.UwbAddress
import androidx.core.uwb.UwbComplexChannel
import androidx.core.uwb.UwbDevice
import androidx.core.uwb.exceptions.UwbHardwareNotAvailableException
import androidx.core.uwb.exceptions.UwbServiceNotAvailableException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 一次测距读数。没有的项（本机不报角度、读数不是有限数）为 null。 */
data class UwbReading(
    val distanceMeters: Float?,
    val azimuthDegrees: Float?,
    val elevationDegrees: Float?,
    /** 收到这条读数的时刻（`SystemClock.elapsedRealtimeNanos()`）。 */
    val receivedNanos: Long,
)

/** 测距流里的一件事。 */
sealed interface UwbEvent {
    /** 会话已建立（只有部分后端会报），还没有读数。 */
    data object Started : UwbEvent
    data class Position(val reading: UwbReading) : UwbEvent
    /** 对端不见了（`RangingResultPeerDisconnected`）：对端停止、走远、被挡住。会话还在，对端回来后继续出读数。 */
    data class PeerLost(val reason: Int) : UwbEvent
    /** 测距失败（`RangingResultFailure`）：这一轮会话结束。 */
    data class Failed(val reason: UwbFailure) : UwbEvent
}

/** `RangingResult.RANGING_FAILURE_REASON_*`。 */
enum class UwbFailure {
    UNKNOWN, BAD_PARAMETERS, FAILED_TO_START, STOPPED_BY_PEER, STOPPED_BY_LOCAL, SYSTEM_POLICY, MAX_RETRY;

    companion object {
        fun fromReason(reason: Int): UwbFailure = when (reason) {
            RangingResult.RANGING_FAILURE_REASON_BAD_PARAMETERS -> BAD_PARAMETERS
            RangingResult.RANGING_FAILURE_REASON_FAILED_TO_START -> FAILED_TO_START
            RangingResult.RANGING_FAILURE_REASON_STOPPED_BY_PEER -> STOPPED_BY_PEER
            RangingResult.RANGING_FAILURE_REASON_STOPPED_BY_LOCAL -> STOPPED_BY_LOCAL
            RangingResult.RANGING_FAILURE_REASON_SYSTEM_POLICY -> SYSTEM_POLICY
            RangingResult.RANGING_FAILURE_REASON_MAX_RR_RETRY_REACHED -> MAX_RETRY
            else -> UNKNOWN
        }
    }
}

/** 调用 UWB 接口时抛出的异常归成几类，界面按类给说明。 */
enum class UwbProblem {
    /** 系统说本机没有 UWB 硬件。 */
    NO_HARDWARE,

    /** UWB 服务不可用：Google Play 服务缺失或太旧，或系统的 UWB 后端不可用。 */
    SERVICE_UNAVAILABLE,

    /** UWB 被关了（系统设置、飞行模式、所在地区不允许）。 */
    UWB_OFF,

    /** 没有「附近设备」（UWB 测距）权限。 */
    PERMISSION,

    /** 上一轮会话还没完全结束。 */
    ALREADY_RUNNING,

    /** 系统不接受这组会话参数（信道、前导码本机不支持等）。 */
    BAD_PARAMETERS,
    UNKNOWN,
    ;

    companion object {
        fun of(error: Throwable): UwbProblem {
            val message = error.message.orEmpty().lowercase(Locale.ROOT)
            return when (error) {
                is UwbHardwareNotAvailableException -> NO_HARDWARE
                is UwbServiceNotAvailableException -> SERVICE_UNAVAILABLE
                is SecurityException -> PERMISSION
                is IllegalArgumentException -> BAD_PARAMETERS
                is IllegalStateException -> when {
                    "already started" in message -> ALREADY_RUNNING
                    "unavailable" in message -> UWB_OFF
                    else -> UNKNOWN
                }
                else -> UNKNOWN
            }
        }
    }
}

/** 测距结果 → 界面数据。纯函数，单元测试用库里真实的结果类构造。 */
object UwbResults {

    fun event(result: RangingResult, receivedNanos: Long): UwbEvent = when (result) {
        is RangingResult.RangingResultPosition -> UwbEvent.Position(reading(result.position, receivedNanos))
        is RangingResult.RangingResultPeerDisconnected -> UwbEvent.PeerLost(result.reason)
        is RangingResult.RangingResultFailure -> UwbEvent.Failed(UwbFailure.fromReason(result.reason))
        else -> UwbEvent.Started
    }

    fun reading(position: RangingPosition, receivedNanos: Long): UwbReading = UwbReading(
        distanceMeters = position.distance?.value?.takeIf { it.isFinite() },
        azimuthDegrees = position.azimuth?.value?.takeIf { it.isFinite() },
        elevationDegrees = position.elevation?.value?.takeIf { it.isFinite() },
        receivedNanos = receivedNanos,
    )
}

/**
 * 测距会话的参数。两边各自用自己知道的东西搭出来，会话号、密钥、信道必须一样，对端地址互为对方。
 * 用单播、静态 STS（`CONFIG_UNICAST_DS_TWR`）、自动刷新率。
 */
object UwbSessionConfig {

    /** 发起方：信道是本机会话给的，对端是响应方的地址，会话码是本机生成的。 */
    fun controller(channel: UwbComplexChannel, sessionCode: Int, controlee: ByteArray): RangingParameters =
        parameters(channel, sessionCode, controlee)

    /** 响应方：信道、会话码、对端地址都来自发起方的配对码。 */
    fun controlee(code: UwbPairing.PairingCode): RangingParameters =
        parameters(UwbComplexChannel(code.channel, code.preamble), code.sessionCode, code.address)

    private fun parameters(channel: UwbComplexChannel, sessionCode: Int, peer: ByteArray) = RangingParameters(
        uwbConfigType = RangingParameters.CONFIG_UNICAST_DS_TWR,
        sessionId = UwbPairing.sessionId(sessionCode),
        subSessionId = 0,
        sessionKeyInfo = UwbPairing.sessionKeyInfo(sessionCode),
        subSessionKeyInfo = null,
        complexChannel = channel,
        peerDevices = listOf(UwbDevice(UwbAddress(peer))),
        updateRateType = RangingParameters.RANGING_UPDATE_RATE_AUTOMATIC,
    )
}

/**
 * 实测刷新率：最近 [windowNanos] 内收到几条读数。读数断了以后窗口里只剩旧的，
 * 超过窗口就算不出来（null），不会一直显示断之前的速率。
 */
class RateMeter(private val windowNanos: Long = 2_000_000_000L) {
    private val times = ArrayDeque<Long>()

    fun add(nanos: Long) {
        times.addLast(nanos)
        trim(nanos)
    }

    fun reset() = times.clear()

    /** 现在的速率（Hz）；不到两条读数、或最近一条已经超出窗口时为 null。 */
    fun hz(nowNanos: Long): Double? {
        trim(nowNanos)
        if (times.size < 2) return null
        val span = times.last() - times.first()
        if (span <= 0L) return null
        return (times.size - 1) * 1e9 / span
    }

    private fun trim(now: Long) {
        while (times.isNotEmpty() && now - times.first() > windowNanos) times.removeFirst()
    }
}

/** 读数的文字格式。负号用「−」，读不到返回 null（界面显示「—」）。 */
object UwbFormat {

    /** 距离（m），两位小数。近处偶尔报出很小的负数（标定偏差），照实显示。 */
    fun distance(meters: Float?): String? = meters?.takeIf { it.isFinite() }?.let { signed(String.format(Locale.ROOT, "%.2f", it)) }

    /** 方位角：整度，「12°」「−8°」。 */
    fun azimuth(degrees: Float?): String? = degrees?.takeIf { it.isFinite() }?.let { "${signed(it.roundToInt().toString())}°" }

    /** 仰角：整度，带正负号，「+4°」「−3°」「0°」。 */
    fun elevation(degrees: Float?): String? = degrees?.takeIf { it.isFinite() }?.roundToInt()?.let {
        when {
            it > 0 -> "+$it°"
            it < 0 -> "−${abs(it)}°"
            else -> "0°"
        }
    }

    /** 刷新率：不到 10 Hz 一位小数，否则整数。 */
    fun rate(hz: Double?): String? = hz?.takeIf { it.isFinite() && it > 0.0 }?.let {
        if (it < 10.0) String.format(Locale.ROOT, "%.1f", it) else it.roundToInt().toString()
    }

    /** 距上次读数多久（s）：不到 10 秒一位小数，否则整数；超过一小时不再写数。 */
    fun age(nanos: Long?): String? {
        if (nanos == null || nanos < 0L) return null
        val seconds = nanos / 1e9
        return when {
            seconds < 10.0 -> String.format(Locale.ROOT, "%.1f", seconds)
            seconds < 3600.0 -> seconds.toInt().toString()
            else -> null
        }
    }

    /** 「-」换成「−」；四舍五入后是零的（「-0.00」）不带负号。 */
    private fun signed(text: String): String {
        if (!text.startsWith("-")) return text
        val body = text.substring(1)
        return if (body.all { it == '0' || it == '.' }) body else "−$body"
    }
}
