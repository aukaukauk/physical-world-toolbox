package dev.toolbox.feature.radioclock

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.fixed
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import java.time.Instant
import java.util.Locale

/** 发送进行到哪。 */
enum class SendPhase {
    IDLE,

    /** 刚点了开始，声音时钟还没对上：这段时间只出静音。 */
    ALIGNING,

    SENDING,
}

/** 上一次为什么停了（用户自己停的不说）。 */
sealed interface SendNote {
    /** 发满了 [SendSession.MAX_SEND_NANOS]。 */
    data object AutoStopped : SendNote

    /** 声音被系统停了：被抢焦点、拔耳机、打不开。 */
    data class Output(val reason: StopReason) : SendNote
}

/**
 * 一次发送的进度（纯数据，状态转换都是纯函数，单元测试覆盖）。
 *
 * @property startedElapsedNanos 点「开始发送」的时刻（`elapsedRealtimeNanos`）；不在发时为 null。
 */
data class SendSession(
    val phase: SendPhase = SendPhase.IDLE,
    val startedElapsedNanos: Long? = null,
    val note: SendNote? = null,
) {
    val active: Boolean get() = phase != SendPhase.IDLE

    /** 开始：先对齐，上一次的停止原因收起。 */
    fun start(nowElapsedNanos: Long): SendSession = SendSession(SendPhase.ALIGNING, nowElapsedNanos)

    /** 声音时钟对上了。 */
    fun aligned(): SendSession = if (phase == SendPhase.ALIGNING) copy(phase = SendPhase.SENDING) else this

    /** 用户停的（点了停止、换台、离开页面）：不说原因。 */
    fun stopped(): SendSession = if (active) SendSession() else this

    /** 发满时间自动停。 */
    fun autoStopped(): SendSession = if (active) SendSession(note = SendNote.AutoStopped) else this

    /** 输出变成没在放：发送中被系统停的记下原因；页面自己停的（[StopReason.REQUESTED]）不说。 */
    fun onOutput(state: AudioOutputState): SendSession {
        if (!active || state !is AudioOutputState.Idle) return this
        val reason = state.lastStop?.takeIf { it != StopReason.REQUESTED }
        return SendSession(note = reason?.let(SendNote::Output))
    }

    /** 到 [nowElapsedNanos] 为止发了多久（毫秒）；不在发时为 null。 */
    fun sentMillis(nowElapsedNanos: Long): Long? =
        startedElapsedNanos?.takeIf { active }?.let { ((nowElapsedNanos - it) / 1_000_000L).coerceAtLeast(0L) }

    /**
     * 把 [nowElapsedNanos] 退到开始后的整秒，不在发时为 0。发了多久页面上只写到秒，
     * 一秒里的各拍这样算出来一样，页面就不用每拍都动。
     */
    fun wholeSecond(nowElapsedNanos: Long): Long {
        val started = startedElapsedNanos?.takeIf { active } ?: return 0L
        return nowElapsedNanos - Math.floorMod(nowElapsedNanos - started, 1_000_000_000L)
    }

    /** 发满了，该自动停了。 */
    fun due(nowElapsedNanos: Long): Boolean =
        active && startedElapsedNanos != null && nowElapsedNanos - startedElapsedNanos >= MAX_SEND_NANOS

    companion object {
        /** 最长连续发 30 分钟：表收信一般几分钟，满音量一直放对扬声器和身边的人都不好。 */
        const val MAX_SEND_NANOS = 30L * 60 * 1_000_000_000L
    }
}

/** 用户选的参数。 */
data class RadioClockSettings(
    val station: TimeStation = TimeStation.BPC,
    val alternateTone: Boolean = false,
    val square: Boolean = false,
) {
    val audioHz: Double get() = station.audioHz(alternateTone)
}

/** 卫星校时没成的原因。 */
enum class SatelliteError {
    TIMEOUT,
    LOCATION_OFF,
    PERMISSION_PERMANENTLY_DENIED,
    PERMISSION_DENIED,

    /** 等的时候页面退到了后台或被别的页面盖住。 */
    INTERRUPTED,
    ;

    companion object {
        /** 页面要权限没要到（或定位开关关着）时，按权限状态分三种说法。 */
        fun declined(permission: PermissionUiState): SatelliteError = when {
            permission.status == PermissionStatus.Granted && !permission.locationEnabled -> LOCATION_OFF
            permission.status == PermissionStatus.PermanentlyDenied -> PERMISSION_PERMANENTLY_DENIED
            else -> PERMISSION_DENIED
        }
    }
}

/** 卫星校时进行到哪。 */
sealed interface SatelliteStatus {
    data object Idle : SatelliteStatus

    data object Waiting : SatelliteStatus

    /** 拿到了卫星时间，结果在 [verdict] 里（采用了或没采用）。 */
    data class Done(val verdict: SatelliteVerdict) : SatelliteStatus

    data class Failed(val error: SatelliteError) : SatelliteStatus
}

/**
 * 台站此刻的时间和这一分钟的码。
 *
 * @property bars 这一分钟每一秒压低的格数（0–10），画成 60 根柱子。
 */
data class StationClock(
    val hour: Int,
    val minute: Int,
    val second: Int,
    val offsetLabel: String,
    val bars: List<Int>,
) {
    /** 「14:23:07」。 */
    val text: String get() = String.format(Locale.ROOT, "%02d:%02d:%02d", hour, minute, second)

    companion object {
        /**
         * [utcMillis] 那一刻台站当地的时间，柱子取这一分钟的码。[masks] 给出某一分钟（起点 UTC 秒）的 60 个掩码，
         * 页面每 200 ms 算一次，传一个按分钟缓存的函数进来。
         */
        fun of(station: TimeStation, utcMillis: Double, masks: (TimeStation, Long) -> IntArray): StationClock {
            val epochSecond = Math.floorDiv(utcMillis.toLong(), 1000L)
            val local = Instant.ofEpochSecond(epochSecond).atZone(station.zone)
            val minuteStart = Math.floorDiv(epochSecond, 60L) * 60L
            return StationClock(
                hour = local.hour,
                minute = local.minute,
                second = local.second,
                offsetLabel = station.offsetLabel(epochSecond),
                bars = masks(station, minuteStart).map(Integer::bitCount),
            )
        }
    }
}

/** 按分钟缓存台站的码：同一分钟里每 200 ms 问一次，只在换分钟、换台时重算。不是线程安全的。 */
class MinuteMasks {
    private var station: TimeStation? = null
    private var minute = Long.MIN_VALUE
    private var masks = IntArray(0)

    fun of(station: TimeStation, minuteStartEpochSecond: Long): IntArray {
        if (station != this.station || minuteStartEpochSecond != minute) {
            masks = TimeCode.masks(station, minuteStartEpochSecond)
            this.station = station
            minute = minuteStartEpochSecond
        }
        return masks
    }
}

/** 状态标签。 */
enum class RadioClockStatus { STANDBY, ALIGNING, SENDING, AUTO_STOPPED, UNSUPPORTED }

/**
 * 电波钟对时的界面状态（纯数据）。
 *
 * @property outputActive 声音输出正在打开或正在出声。
 * @property route 声音从哪里出来：在放时是实际的路由，没在放时是系统给媒体声音选的设备。
 * @property routeKnown [route] 是问过系统的。刚打开页面、系统还没答时为 false：输出那一格先空着，不先写「扬声器」再改口。
 * @property reference 现在用的时间来源（发送中是这次发送用的）。
 * @property satelliteSupported 本机有卫星定位：没有时不出「用卫星校时」。
 * @property audioCheckAvailable 硬件体检有「声音」那一栏（本机有扬声器和麦克风）：没有时底栏不出次按钮。
 * @property clock 台站此刻的时间；页面还没订阅时为 null。
 * @property nowElapsedNanos 算 [clock] 的那一刻（单调时钟），只到 [SendSession.wholeSecond]，给 [sentMillis] 用。
 * @property volume 媒体音量和它的最大值；读不到时为 null。
 */
data class RadioClockUiState(
    val supported: Boolean = true,
    val settings: RadioClockSettings = RadioClockSettings(),
    val session: SendSession = SendSession(),
    val outputActive: Boolean = false,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val reference: TimeKind = TimeKind.SYSTEM,
    val satellite: SatelliteStatus = SatelliteStatus.Idle,
    val satelliteSupported: Boolean = true,
    val audioCheckAvailable: Boolean = false,
    val clock: StationClock? = null,
    val nowElapsedNanos: Long = 0L,
    val volume: Pair<Int, Int>? = null,
    val routeKnown: Boolean = true,
) {
    /** 页面上写的输出设备；还不知道时为 null。 */
    val shownRoute: OutputRoute? get() = route.takeIf { routeKnown }

    /** 正在发（或正在打开声音）：亮屏、主按钮显示「停止」。 */
    val sending: Boolean get() = session.active || outputActive

    val status: RadioClockStatus
        get() = when {
            !supported -> RadioClockStatus.UNSUPPORTED
            session.phase == SendPhase.ALIGNING -> RadioClockStatus.ALIGNING
            session.phase == SendPhase.SENDING -> RadioClockStatus.SENDING
            session.note == SendNote.AutoStopped -> RadioClockStatus.AUTO_STOPPED
            else -> RadioClockStatus.STANDBY
        }

    /** 停下的原因（读数区最下面一行）；没有为 null。 */
    @get:StringRes
    val stopMessage: Int?
        get() = when (val note = session.note) {
            SendNote.AutoStopped -> R.string.radioclock_auto_stopped
            is SendNote.Output -> note.reason.message
            null -> null
        }

    /** 发送中不能改台、声音频率、波形（换台的做法是先停下，见页面）。 */
    val controlsLocked: Boolean get() = session.active

    /** 这次发了多久（毫秒）；不在发时为 null。 */
    val sentMillis: Long? get() = session.sentMillis(nowElapsedNanos)

    val bluetooth: Boolean get() = route == OutputRoute.BLUETOOTH

    val satelliteWaiting: Boolean get() = satellite == SatelliteStatus.Waiting

    companion object {
        /** 刚打开页面、第一拍还没来时：时间来源 [reference] 已经知道，时间、音量、输出设备还不知道。 */
        fun opening(supported: Boolean, satelliteSupported: Boolean, audioCheckAvailable: Boolean, reference: TimeKind) = RadioClockUiState(
            supported = supported,
            satelliteSupported = satelliteSupported,
            audioCheckAvailable = audioCheckAvailable,
            reference = reference,
            routeKnown = false,
        )
    }
}

/** 页面上的数字格式（纯函数）。 */
object RadioClockFormat {

    /** 「13.7 kHz」「9.8 kHz」：数字和单位之间是不换行空格。 */
    fun khz(hz: Double): String = "${fixed(hz / 1000, 1)}\u00A0kHz"

    /** 「68.5 kHz」这类载波：整千赫时不带小数。 */
    fun carrierKhz(hz: Int): String =
        if (hz % 1000 == 0) "${hz / 1000}\u00A0kHz" else "${fixed(hz / 1000.0, 1)}\u00A0kHz"

    /** 已发送时长拆成分、秒。 */
    fun minutesSeconds(millis: Long): Pair<Int, Int> {
        val total = (millis / 1000).toInt().coerceAtLeast(0)
        return total / 60 to total % 60
    }

    /** 媒体音量的百分比（四舍五入）；最大值不是正数时为 null。 */
    fun volumePercent(volume: Int, max: Int): Int? =
        if (max <= 0) null else ((volume.coerceIn(0, max) * 100.0 / max) + 0.5).toInt()

    /** 两个来源差多少秒（绝对值，一位小数）。 */
    fun seconds(millis: Double): String = fixed(kotlin.math.abs(millis) / 1000, 1)

    /** 差不到这么多（毫秒）算「一致」。 */
    const val SAME_MILLIS = 50.0
}
