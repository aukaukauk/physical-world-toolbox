package dev.toolbox.feature.friction

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update

/**
 * 摩擦系数。只在「抬高中」按 100 Hz 订阅加速度计，每条读数喂给一个新的 [SlipDetector]（Default 线程），
 * 有事件就记进 [FrictionSession]。「手动锁定」的点击也送进同一个协程里再碰检测器，不从主线程直接调。
 * 实时数每帧最多交给界面一次，末位带回差。结果只留在 ViewModel 里，离开页面即清。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FrictionViewModel(
    sources: DataSources,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
) : ViewModel() {
    private val source = sources.sensor(DataSourceId.ACCELEROMETER)

    private val session = MutableStateFlow(FrictionSession())

    /** 「重试」时加一：先注销再重新注册。 */
    private val attempt = MutableStateFlow(0)

    private val sensitivityState = MutableStateFlow(Sensitivity.MEDIUM)

    /** 主线程写、读数线程每条读一次。 */
    @Volatile
    private var sensitivity = Sensitivity.MEDIUM

    /** 「手动锁定」的点击；连点几下只算一次。 */
    private val manualLocks = Channel<Unit>(Channel.CONFLATED)

    /** 末位的回差：μ 0.01、角度和速度 0.1。只在界面那一路（单个收集者）里用。 */
    private val steadyMu = DisplayHysteresis(MU_STEP)
    private val steadyAngle = DisplayHysteresis(TENTH)
    private val steadyRate = DisplayHysteresis(TENTH)

    private sealed interface Input {
        class Reading(val reading: SensorReading) : Input

        data object ManualLock : Input
    }

    private val lifting: Flow<Boolean> = session.map { it.stage == FrictionStage.LIFTING }.distinctUntilChanged()

    private val detected: Flow<SlipLive?> = combine(lifting, attempt) { on, _ -> on }
        .flatMapLatest { on ->
            val s = source
            if (!on || s == null) {
                flowOf(null)
            } else {
                flow<SlipLive?> {
                    emit(null)
                    // 上一次抬高时留下、没来得及处理的点击不算
                    manualLocks.tryReceive()
                    // 数据流会先补发最近一条，可能是别的页面留下的旧读数
                    val since = clock()
                    val detector = SlipDetector { sensitivity }
                    merge(
                        s.readings(PERIOD_MICROS).map { Input.Reading(it) },
                        manualLocks.receiveAsFlow().map { Input.ManualLock },
                    ).collect { input ->
                        val event = when (input) {
                            is Input.Reading -> {
                                val r = input.reading
                                if (r.timestampNanos < since) return@collect
                                detector.add(r.timestampNanos, r.x, r.y, r.z)
                            }
                            Input.ManualLock -> detector.lockManual()
                        }
                        event?.let { e -> session.update { it.onEvent(e) } }
                        emit(detector.live())
                    }
                }
            }
        }
        .flowOn(Dispatchers.Default)

    private val live: Flow<FrictionLive?> = detected
        .distinctUntilChanged()
        .perFrame()
        .map { l -> l?.let(::steady) ?: resetSteady() }
        .distinctUntilChanged()

    private val status: Flow<SensorStatus> = source?.status ?: flowOf(SensorStatus.Idle)

    val state: StateFlow<FrictionUiState> = combine(session, live, status, sensitivityState) { s, l, st, sens ->
        val liftingNow = s.stage == FrictionStage.LIFTING
        FrictionUiState(
            available = source != null,
            stage = s.stage,
            history = s.history,
            outcome = s.outcome,
            live = if (liftingNow) l else null,
            failure = liftingNow && st is SensorStatus.Unavailable,
            sensitivity = sens,
        )
    }.stateInScreen(viewModelScope, FrictionUiState(available = source != null))

    /** 主按钮：开始 / 停止 / 再测一次。 */
    fun toggle() {
        if (source == null) return
        session.update { it.toggle() }
    }

    /** 停止（离开页面、退到后台时也调用）。 */
    fun stop() = session.update { it.stop() }

    /** 「手动锁定」：交给读数协程去执行；不在抬高中时不理。 */
    fun lockManual() {
        if (session.value.stage == FrictionStage.LIFTING) manualLocks.trySend(Unit)
    }

    fun clear() = session.update { it.clear() }

    fun selectSensitivity(index: Int) {
        val s = Sensitivity.entries.getOrNull(index) ?: return
        sensitivity = s
        sensitivityState.value = s
    }

    fun retry() = attempt.update { it + 1 }

    private fun steady(l: SlipLive): FrictionLive = FrictionLive(
        angleDeg = steadyAngle.apply(l.angleDeg.toFloat()).toDouble(),
        mu = steadyMu.apply(FrictionMath.mu(l.angleDeg).toFloat()).toDouble(),
        liftRate = l.liftRate?.let { steadyRate.apply(it.toFloat()).toDouble() },
        sliding = l.sliding,
    )

    private fun resetSteady(): FrictionLive? {
        steadyMu.reset()
        steadyAngle.reset()
        steadyRate.reset()
        return null
    }

    private companion object {
        /** 100 Hz：中位数和各时间窗按这个量级定；别的页面要得更快时会收到更密的读数，检测器按真实时间戳算。 */
        const val PERIOD_MICROS = 10_000
        const val MU_STEP = 0.01f
        const val TENTH = 0.1f
    }
}
