package dev.toolbox.feature.uwb

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.uwb.RangingResult
import androidx.core.uwb.UwbAvailabilityCallback
import androidx.core.uwb.UwbClientSessionScope
import androidx.core.uwb.UwbControllerSessionScope
import androidx.core.uwb.UwbManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/** 本机能不能测：按顺序排查。 */
enum class UwbSupport {
    /** Android 11 及以下：系统没有 UWB 接口。 */
    TOO_OLD,

    /** 本机没有 UWB 硬件。 */
    NO_HARDWARE,

    /** 正在查 UWB 服务、准备本机会话。 */
    CHECKING,

    /** Google Play 服务（或系统的 UWB 后端）不可用。 */
    SERVICE_UNAVAILABLE,

    /** UWB 被关了：系统设置、飞行模式、所在地区限制。 */
    UWB_OFF,

    /** 准备本机会话时出了别的错，见 [UwbUiState.problemDetail]。 */
    ERROR,
    READY,
}

/** 本机这一端扮演的角色。发起方定信道和会话码，响应方照着发起方的配对码加入。 */
enum class UwbRole { CONTROLLER, CONTROLEE }

/** 测距会话进行到哪一步。 */
enum class UwbPhase {
    IDLE,

    /** 已经开始，还没收到读数（等对端也点开始）。 */
    STARTING,
    RANGING,

    /** 对端丢失（停止、走远、遮挡）：会话还在，对端回来会接着出读数。 */
    PEER_LOST,

    /** 这一轮失败，见 [UwbUiState.failure] 或 [UwbUiState.startProblem]。 */
    FAILED,
}

/**
 * 本机这一端：地址、（发起方的）信道和会话码、本机报不报角度。
 * 在同一个会话对象里不变；换角色或「换一组」时重新生成。
 */
data class UwbLocal(
    val role: UwbRole,
    val addressHex: String,
    val channel: Int? = null,
    val preamble: Int? = null,
    val sessionCode: Int? = null,
    val distanceSupported: Boolean = true,
    val azimuthSupported: Boolean = true,
    val elevationSupported: Boolean = true,
) {
    /** 发起方给响应方输入的配对码；响应方为 null。 */
    val pairingCode: String?
        get() = if (channel != null && preamble != null && sessionCode != null) {
            UwbPairing.formatPairingCode(UwbPairing.PairingCode(addressHex, channel, preamble, sessionCode))
        } else {
            null
        }

    val addressText: String get() = UwbPairing.group(addressHex)
}

/**
 * UWB 测距的界面状态（纯数据）。
 *
 * @property reading 最近一次读数；停止、对端丢失以后仍保留最后一次（[ageNanos] 说明多久没更新）。
 * @property ageNanos 距最近一次读数多久。
 * @property rateHz 最近 2 秒的实测刷新率。
 */
data class UwbUiState(
    val support: UwbSupport = UwbSupport.CHECKING,
    val problemDetail: String? = null,
    val role: UwbRole = UwbRole.CONTROLLER,
    val local: UwbLocal? = null,
    val inputError: UwbPairing.InputError? = null,
    val phase: UwbPhase = UwbPhase.IDLE,
    val failure: UwbFailure? = null,
    val startProblem: UwbProblem? = null,
    val reading: UwbReading? = null,
    val ageNanos: Long? = null,
    val rateHz: Double? = null,
) {
    val running: Boolean get() = phase == UwbPhase.STARTING || phase == UwbPhase.RANGING || phase == UwbPhase.PEER_LOST
    val canStart: Boolean get() = support == UwbSupport.READY && local != null
}

/**
 * UWB 测距（Jetpack UWB，经 Google Play 服务或系统的 UWB 后端）。
 *
 * - 页面拿到权限、展开完以后调 [setActive]：查 UWB 是否可用、监听开关变化、为当前角色准备本机会话（得到本机地址）。
 *   准备会话不开射频；点「开始测距」才真正测（`prepareSession(...).collect`）。
 * - 停止、退到后台、离开页面（页面调 [stop]）、ViewModel 清掉时结束测距：取消收集，库在 `awaitClose` 里停止会话。
 *   本机会话对象留着，回来再点开始时地址不变，不用重新交换。
 * - Android 11 及以下、本机没有 UWB：不碰 UWB 接口。
 */
class UwbViewModel(
    /** 第一次用到时才建 `UwbManager`（`UwbManager.createInstance(applicationContext)`）。 */
    private val createManager: () -> UwbManager,
    hardwarePresent: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
) : ViewModel() {

    private val initialSupport = when {
        sdkInt < Build.VERSION_CODES.S -> UwbSupport.TOO_OLD
        !hardwarePresent -> UwbSupport.NO_HARDWARE
        else -> UwbSupport.CHECKING
    }
    /** 系统版本和硬件都够：页面据此决定要不要申请权限。 */
    val usable: Boolean = initialSupport == UwbSupport.CHECKING

    private val core = MutableStateFlow(UwbUiState(support = initialSupport))
    private val rate = RateMeter()

    private var manager: UwbManager? = null
    private var session: UwbClientSessionScope? = null
    private var active = false
    private var prepareJob: Job? = null
    private var rangingJob: Job? = null
    private var availabilityRegistered = false

    /** 每 250 ms 一次：更新「距上次读数」和实测刷新率。 */
    private val ticks: Flow<Long> = flow {
        while (true) {
            emit(SystemClock.elapsedRealtimeNanos())
            delay(TICK_MILLIS)
        }
    }

    val state: StateFlow<UwbUiState> = combine(core, ticks) { s, now ->
        s.copy(
            ageNanos = s.reading?.let { (now - it.receivedNanos).coerceAtLeast(0L) },
            rateHz = if (s.running) rate.hz(now) else null,
        )
    }.stateInScreen(viewModelScope, core.value)

    /** 权限到位、页面展开完时由页面置 true；收回权限时置 false。 */
    fun setActive(value: Boolean) {
        if (!usable || value == active) return
        active = value
        if (value) {
            registerAvailability()
            if (session == null) prepare()
        } else {
            stop()
            unregisterAvailability()
        }
    }

    fun selectRole(role: UwbRole) {
        if (role == core.value.role) return
        stop()
        session = null
        core.update { UwbUiState(support = it.support, problemDetail = it.problemDetail, role = role) }
        if (active) prepare()
    }

    /** 换一组：重新准备本机会话（新的地址；发起方还有新的会话码、可能换信道）。 */
    fun regenerate() {
        stop()
        session = null
        core.update { UwbUiState(support = it.support, problemDetail = it.problemDetail, role = it.role) }
        if (active) prepare()
    }

    /** 服务不可用、UWB 关着、出错之后再试一次。 */
    fun retry() {
        if (!active) return
        session = null
        prepare()
    }

    /** 输入框改了：清掉上次的输入错误。输入框的文字在页面里（避免异步状态让光标乱跳）。 */
    fun onPeerTextEdited() {
        if (core.value.inputError != null) core.update { it.copy(inputError = null) }
    }

    fun toggle(peerText: String) = if (core.value.running) stop() else start(peerText)

    /**
     * 按输入的对端信息开始测距。输入不对时只给出 [UwbUiState.inputError]。
     *
     * @param peerText 发起方输入响应方的地址，响应方输入发起方的配对码。
     */
    fun start(peerText: String) {
        val s = core.value
        val scope = session ?: return
        val local = s.local ?: return
        if (s.running || s.support != UwbSupport.READY) return
        val localAddress = scope.localAddress.address
        val parameters = when (local.role) {
            UwbRole.CONTROLLER -> {
                val controller = scope as? UwbControllerSessionScope ?: return
                val code = local.sessionCode ?: return
                when (val parsed = UwbPairing.parseAddress(peerText, localAddress)) {
                    is UwbPairing.Parsed.Invalid -> return core.update { it.copy(inputError = parsed.error) }
                    is UwbPairing.Parsed.Ok -> UwbSessionConfig.controller(controller.uwbComplexChannel, code, parsed.value)
                }
            }
            UwbRole.CONTROLEE -> when (val parsed = UwbPairing.parsePairingCode(peerText, localAddress)) {
                is UwbPairing.Parsed.Invalid -> return core.update { it.copy(inputError = parsed.error) }
                is UwbPairing.Parsed.Ok -> UwbSessionConfig.controlee(parsed.value)
            }
        }
        rate.reset()
        core.update {
            it.copy(phase = UwbPhase.STARTING, inputError = null, failure = null, startProblem = null, reading = null)
        }
        rangingJob = viewModelScope.launch {
            try {
                scope.prepareSession(parameters)
                    .transformWhile { result ->
                        emit(result)
                        result !is RangingResult.RangingResultFailure
                    }
                    .collect { onResult(it) }
                // 流自己结束（失败之后，或后端关了会话）
                core.update { if (it.running) it.copy(phase = UwbPhase.IDLE) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ranging failed", e)
                val problem = UwbProblem.of(e)
                core.update { it.copy(phase = UwbPhase.FAILED, startProblem = problem, problemDetail = e.message) }
                if (problem == UwbProblem.UWB_OFF) core.update { it.copy(support = UwbSupport.UWB_OFF) }
            }
        }
    }

    /** 结束测距（停止、退到后台、离开页面）。最后一次读数留着显示。 */
    fun stop() {
        rangingJob?.cancel()
        rangingJob = null
        core.update { if (it.running) it.copy(phase = UwbPhase.IDLE) else it }
    }

    private fun onResult(result: RangingResult) {
        val now = SystemClock.elapsedRealtimeNanos()
        when (val event = UwbResults.event(result, now)) {
            UwbEvent.Started -> Unit
            is UwbEvent.Position -> {
                rate.add(now)
                core.update { it.copy(phase = UwbPhase.RANGING, reading = event.reading) }
            }
            is UwbEvent.PeerLost -> {
                rate.reset()
                core.update { it.copy(phase = UwbPhase.PEER_LOST) }
            }
            is UwbEvent.Failed -> {
                Log.w(TAG, "ranging result failure ${event.reason}")
                core.update { it.copy(phase = UwbPhase.FAILED, failure = event.reason) }
            }
        }
    }

    private fun uwbManager(): UwbManager = manager ?: createManager().also { manager = it }

    /** 为当前角色准备本机会话：查可用性，拿本机地址、信道和能力。不开射频。 */
    private fun prepare() {
        prepareJob?.cancel()
        val role = core.value.role
        core.update { it.copy(support = UwbSupport.CHECKING, problemDetail = null, local = null) }
        prepareJob = viewModelScope.launch {
            try {
                val m = uwbManager()
                if (!m.isAvailable()) {
                    core.update { it.copy(support = UwbSupport.UWB_OFF) }
                    return@launch
                }
                val scope = when (role) {
                    UwbRole.CONTROLLER -> m.controllerSessionScope()
                    UwbRole.CONTROLEE -> m.controleeSessionScope()
                }
                session = scope
                core.update { it.copy(support = UwbSupport.READY, local = describe(role, scope)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "prepare $role failed", e)
                val support = when (UwbProblem.of(e)) {
                    UwbProblem.NO_HARDWARE -> UwbSupport.NO_HARDWARE
                    UwbProblem.SERVICE_UNAVAILABLE -> UwbSupport.SERVICE_UNAVAILABLE
                    UwbProblem.UWB_OFF -> UwbSupport.UWB_OFF
                    else -> UwbSupport.ERROR
                }
                core.update { it.copy(support = support, problemDetail = e.message) }
            }
        }
    }

    private fun describe(role: UwbRole, scope: UwbClientSessionScope): UwbLocal {
        val caps = scope.rangingCapabilities
        val channel = (scope as? UwbControllerSessionScope)?.uwbComplexChannel
        return UwbLocal(
            role = role,
            addressHex = UwbPairing.hex(scope.localAddress.address),
            channel = channel?.channel,
            preamble = channel?.preambleIndex,
            sessionCode = if (role == UwbRole.CONTROLLER) UwbPairing.randomSessionCode() else null,
            distanceSupported = caps.isDistanceSupported,
            azimuthSupported = caps.isAzimuthalAngleSupported,
            elevationSupported = caps.isElevationAngleSupported,
        )
    }

    // ── UWB 开关（飞行模式、系统设置）──

    private val availabilityCallback = object : UwbAvailabilityCallback {
        override fun onUwbStateChanged(isAvailable: Boolean, reason: Int) {
            viewModelScope.launch {
                Log.i(TAG, "uwb available=$isAvailable reason=$reason")
                if (!isAvailable) {
                    stop()
                    core.update { it.copy(support = UwbSupport.UWB_OFF) }
                } else if (active && core.value.support == UwbSupport.UWB_OFF) {
                    session = null
                    prepare()
                }
            }
        }
    }

    private fun registerAvailability() {
        if (availabilityRegistered) return
        try {
            uwbManager().setUwbAvailabilityCallback(DirectExecutor, availabilityCallback)
            availabilityRegistered = true
        } catch (e: Exception) {
            // 有的后端不支持监听：只是开关变化时不自动更新，「重试」照样能用
            Log.w(TAG, "availability callback not set", e)
        }
    }

    private fun unregisterAvailability() {
        if (!availabilityRegistered) return
        availabilityRegistered = false
        try {
            manager?.clearUwbAvailabilityCallback()
        } catch (e: Exception) {
            Log.w(TAG, "availability callback not cleared", e)
        }
    }

    override fun onCleared() {
        rangingJob?.cancel()
        unregisterAvailability()
    }

    private object DirectExecutor : Executor {
        override fun execute(command: Runnable) = command.run()
    }

    companion object {
        private const val TAG = "UwbRanging"
        const val TICK_MILLIS = 250L


    }
}
