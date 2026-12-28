package dev.toolbox.feature.irshutter

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.feature.irremote.SendBlock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 页面用到的红外发射头。真机上是 [IrTransmitter]，测试里传假的。 */
interface ShutterEmitter {
    val hasEmitter: Boolean
    val carrierRanges: List<IntRange>

    /** 阻塞到这一段发完；系统拒绝时抛 [RuntimeException]。 */
    suspend fun transmit(pattern: IrPattern)
}

/** 系统的消费红外：有没有发射头、频段只在构造时读一次。 */
class SystemShutterEmitter(private val transmitter: IrTransmitter) : ShutterEmitter {
    override val hasEmitter: Boolean = transmitter.hasEmitter
    override val carrierRanges: List<IntRange> = transmitter.carrierRanges
    override suspend fun transmit(pattern: IrPattern) = transmitter.transmit(pattern)
}

/** 间隔拍摄的阶段：待机、拍摄中、拍够了张数、中途停下。 */
enum class ShutterPhase { IDLE, RUNNING, DONE, STOPPED }

/** 间隔拍摄为什么停下：页面离开了前台、发射失败。用户自己停、改设置停时没有原因。 */
enum class ShutterStopReason { BACKGROUND, FAILED }

/**
 * 红外快门的界面状态（纯数据，预览里直接构造）。
 *
 * @property hasEmitter 本机有没有红外发射头。
 * @property carrierRanges 发射头公布的载波频段（Hz）；没有发射头或系统没公布时为空。
 * @property shotsTaken 这一轮已经发出去的快门次数（只发不收，不知道相机拍没拍）。
 * @property nextInMillis 离下一张还有多少毫秒；不在间隔拍摄时为 null。
 * @property sending 正在发射。
 * @property failure 上一次发射失败时系统给的原因。
 */
data class IrShutterUiState(
    val hasEmitter: Boolean = true,
    val carrierRanges: List<IntRange> = emptyList(),
    val brand: CameraBrand = CameraBrand.SONY,
    val command: ShutterCommand = ShutterCommand.SHUTTER,
    val intervalIndex: Int = DEFAULT_INTERVAL_INDEX,
    val shotsIndex: Int = DEFAULT_SHOTS_INDEX,
    val phase: ShutterPhase = ShutterPhase.IDLE,
    val stopReason: ShutterStopReason? = null,
    val shotsTaken: Int = 0,
    val nextInMillis: Long? = null,
    val sending: Boolean = false,
    val failure: String? = null,
) {
    val running: Boolean get() = phase == ShutterPhase.RUNNING
    val commands: List<ShutterCommand> get() = ShutterCodes.commands(brand)
    val intervalSeconds: Int get() = INTERVAL_LADDER_SECONDS[intervalIndex.coerceIn(INTERVAL_LADDER_SECONDS.indices)]

    /** 设定的张数；null 是不限。 */
    val shots: Int? get() = SHOTS_LADDER[shotsIndex.coerceIn(SHOTS_LADDER.indices)]

    /** 快门里写的张数；还没拍、发的是录像指令（发一次是开始，再发一次是停）时为 null。 */
    val shownShots: Int? get() = shotsTaken.takeIf { it > 0 && command != ShutterCommand.VIDEO }

    val pattern: IrPattern by lazy { ShutterCodes.pattern(brand, command) }
    val plan: Pair<ShutterPlan?, SendBlock?> by lazy { planShutter(pattern, hasEmitter, carrierRanges) }

    /** 大快门能不能点：发得出去、没在间隔拍摄、没在发。 */
    val canShoot: Boolean get() = plan.first != null && !running && !sending

    /** 这条指令能不能间隔拍：录像指令只能单次发。 */
    val canRun: Boolean get() = command != ShutterCommand.VIDEO && plan.first != null

    /** 主按钮能不能点：拍摄中总能停；不在拍时要能间隔拍、手上没有正在发的。 */
    val canToggleRun: Boolean get() = running || (canRun && !sending)
}

/**
 * 红外快门。单拍和间隔拍摄共用一把锁，同一时刻只发一段（`ConsumerIrManager.transmit` 一次只能发一段）。
 * 页面离开、退到后台时页面调用 [stopAll]。只在主线程调用。
 *
 * @param nowMillis 单调时钟（真机上 `SystemClock::elapsedRealtime`）。
 */
class IrShutterViewModel(
    private val emitter: ShutterEmitter,
    private val options: ToolOptions = ToolOptions.None,
    private val nowMillis: () -> Long,
) : ViewModel() {

    private val _state = MutableStateFlow(
        IrShutterUiState(
            hasEmitter = emitter.hasEmitter,
            carrierRanges = emitter.carrierRanges,
            brand = options.choice(OptionKey.BRAND, CameraBrand.SONY),
            intervalIndex = options.int(OptionKey.INTERVAL, DEFAULT_INTERVAL_INDEX, INTERVAL_LADDER_SECONDS.indices),
            shotsIndex = options.int(OptionKey.SHOTS, DEFAULT_SHOTS_INDEX, SHOTS_LADDER.indices),
        ).let { s -> s.copy(command = options.choice(OptionKey.COMMAND, s.command).takeIf { it in s.commands } ?: s.command) },
    )
    val state: StateFlow<IrShutterUiState> = _state.asStateFlow()

    private val transmitLock = Mutex()

    /** 间隔拍摄的协程（拍完以后留着已结束的那个，取消它不做事）。 */
    private var runJob: Job? = null

    /** 单拍的协程。 */
    private var shotJob: Job? = null

    /** 点一下发一次。拍摄中、正在发、发不了时不做事。 */
    fun shootOnce() {
        val s = _state.value
        if (!s.canShoot) return
        val pattern = s.plan.first?.pattern ?: return
        _state.update { it.copy(phase = ShutterPhase.IDLE, stopReason = null, sending = true, failure = null) }
        shotJob = viewModelScope.launch {
            try {
                transmitLock.withLock { emitter.transmit(pattern) }
                _state.update { it.copy(shotsTaken = it.shotsTaken + 1) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // 阻塞中的发射在取消后才失败时，异常会原样传回已取消的协程；这时 stopAll 已经收尾，不能再写失败
                currentCoroutineContext().ensureActive()
                // 系统拒绝（载波不支持、发射头忙、厂商实现抛错）：记下原因
                _state.update { it.copy(failure = e.failureText()) }
            } finally {
                // 被取消时 stopAll 已经清了；这时可能已经开始了新的一次，不能再去改它的状态
                if (currentCoroutineContext().isActive) _state.update { it.copy(sending = false) }
            }
        }
    }

    /** 开始 / 停止间隔拍摄。开始时张数清零；用户自己停的不写原因。 */
    fun toggleRun() {
        if (_state.value.running) {
            stopRun(reason = null)
            return
        }
        val s = _state.value
        if (!s.canToggleRun) return
        val pattern = s.plan.first?.pattern ?: return
        val intervalMillis = s.intervalSeconds * 1000L
        val shots = s.shots
        _state.update {
            it.copy(
                phase = ShutterPhase.RUNNING, stopReason = null, shotsTaken = 0,
                nextInMillis = null, failure = null,
            )
        }
        runJob = viewModelScope.launch {
            try {
                runIntervals(
                    intervalMillis = intervalMillis,
                    shots = shots,
                    nowMillis = nowMillis,
                    shoot = {
                        _state.update { it.copy(sending = true, nextInMillis = 0) }
                        try {
                            transmitLock.withLock { emitter.transmit(pattern) }
                        } finally {
                            // 被取消时 stopRun 已经清了；这时可能已经开始了新的一轮，不能再去改它的状态
                            if (currentCoroutineContext().isActive) _state.update { it.copy(sending = false) }
                        }
                    },
                    onShot = { taken -> _state.update { it.copy(shotsTaken = taken) } },
                    onTick = { remaining -> _state.update { it.copy(nextInMillis = remaining) } },
                )
                _state.update { it.copy(phase = ShutterPhase.DONE, nextInMillis = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // 阻塞中的发射在取消后才失败时，异常会原样传回已取消的协程；这时 stopRun 已经收尾，
                // 而且可能已经开始了新的一轮，不能再把它写成发射失败
                currentCoroutineContext().ensureActive()
                _state.update {
                    it.copy(
                        phase = ShutterPhase.STOPPED, stopReason = ShutterStopReason.FAILED,
                        failure = e.failureText(), nextInMillis = null,
                    )
                }
            }
        }
    }

    /** 页面离开前台：停掉间隔拍摄（标明原因）和正在发的单拍。 */
    fun stopAll() {
        if (_state.value.running) stopRun(ShutterStopReason.BACKGROUND)
        shotJob?.cancel()
        shotJob = null
        _state.update { it.copy(sending = false) }
    }

    fun selectBrand(brand: CameraBrand) {
        if (brand == _state.value.brand) return
        stopForSettings()
        _state.update {
            val command = if (it.command in ShutterCodes.commands(brand)) it.command else ShutterCommand.SHUTTER
            it.copy(brand = brand, command = command)
        }
        saveOptions()
    }

    fun selectCommand(command: ShutterCommand) {
        val s = _state.value
        if (command == s.command || command !in s.commands) return
        stopForSettings()
        _state.update { it.copy(command = command) }
        saveOptions()
    }

    /** 间隔往长（[up]）或往短走一档，到头不动。 */
    fun stepInterval(up: Boolean) {
        val next = _state.value.intervalIndex + if (up) 1 else -1
        if (next !in INTERVAL_LADDER_SECONDS.indices) return
        stopForSettings()
        _state.update { it.copy(intervalIndex = next) }
        saveOptions()
    }

    /** 张数往多（[up]）或往少走一档，到头不动。 */
    fun stepShots(up: Boolean) {
        val next = _state.value.shotsIndex + if (up) 1 else -1
        if (next !in SHOTS_LADDER.indices) return
        stopForSettings()
        _state.update { it.copy(shotsIndex = next) }
        saveOptions()
    }

    private fun saveOptions() {
        val s = _state.value
        options.put(OptionKey.BRAND, s.brand)
        options.put(OptionKey.COMMAND, s.command)
        options.put(OptionKey.INTERVAL, s.intervalIndex)
        options.put(OptionKey.SHOTS, s.shotsIndex)
    }

    /** 拍摄中改设置：先停下（不写原因），再应用新设置。 */
    private fun stopForSettings() {
        if (_state.value.running) stopRun(reason = null)
    }

    private fun stopRun(reason: ShutterStopReason?) {
        runJob?.cancel()
        runJob = null
        _state.update {
            it.copy(phase = ShutterPhase.STOPPED, stopReason = reason, nextInMillis = null, sending = false)
        }
    }

    private fun RuntimeException.failureText(): String = message ?: javaClass.simpleName
}
