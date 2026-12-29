package dev.toolbox.feature.dice

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.noiserng.NoiseParams
import dev.toolbox.feature.noiserng.NoiseSource
import dev.toolbox.feature.noiserng.SensorInput
import java.security.SecureRandom
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 骰子。页面可见时按默认 60 Hz 订阅加速度计，读数到达以后就在那条线程上喂给 [ShakeDetector]，摇动事件回到主线程。
 * 点数由 [DiceRandom] 决定，掷出去以后才取，骰子滚到取到为止；和怎么摇、摇多猛没有关系；没有加速度计时照样能点按钮掷。
 * 什么时候停由页面上的动画说了算（[onStopped]）。
 */
class DiceViewModel internal constructor(
    private val source: SensorSource?,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val options: ToolOptions = ToolOptions.None,
    private val random: DiceRandom,
) : ViewModel() {
    /** @param seed 「随机数」的公开种子。 */
    constructor(sources: DataSources, options: ToolOptions, seed: () -> ByteArray) : this(
        source = sources.sensor(DataSourceId.ACCELEROMETER),
        options = options,
        random = SecureRandom().let { system ->
            DiceRandom(
                sensors = listOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE, NoiseSource.MAGNETOMETER).mapNotNull { s ->
                    sources.sensor(s.dataSource!!)?.let { s to SensorInput(it.readings(NoiseParams.SAMPLE_PERIOD_MICROS), it.info.resolution) }
                }.toMap(),
                seed = seed,
                secureBytes = system::nextBytes,
                clock = SystemClock::elapsedRealtimeNanos,
            )
        },
    )

    /** 停下后这个时刻之前不认新的摇动；主线程写、读数线程读，和读数时间戳同一个时钟。 */
    @Volatile
    private var quietUntilNanos = Long.MIN_VALUE

    private val session = MutableStateFlow(
        DiceUiState.restore(
            saved = options.read(OptionKey.DICE),
            modifier = options.int(OptionKey.MODIFIER, 0, -DiceMath.MAX_MODIFIER..DiceMath.MAX_MODIFIER),
            pick = options.choice(OptionKey.PICK, DicePick.SUM),
        ),
    )

    private val _knocks = MutableSharedFlow<Boolean>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 摇动中骰子撞了一下盒壁，值是撞得重不重。没人收着就丢掉，不补。 */
    val knocks: SharedFlow<Boolean> = _knocks.asSharedFlow()

    /** 订阅读数；本身只发一个占位值，让它能和状态合在一起随页面开关。 */
    private val listening: Flow<Unit> = flow {
        emit(Unit)
        val s = source ?: return@flow
        try {
            shakeEvents(s).collect(::onShake)
        } finally {
            session.update { it.shakeCancelled() }
        }
    }

    private fun shakeEvents(s: SensorSource): Flow<ShakeEvent> = flow {
        // 数据流会先补发最近一条，可能是别的页面留下的旧读数
        val since = clock()
        val detector = ShakeDetector { quietUntilNanos }
        s.readings.collect { r ->
            if (r.timestampNanos < since) return@collect
            detector.add(r.timestampNanos, r.x, r.y, r.z)?.let { emit(it) }
        }
    }.flowOn(SensorThread.dispatcher)

    /** 等随机数；和 [listening] 一样只发一个占位值。 */
    private val deciding: Flow<Unit> = flow {
        emit(Unit)
        // 上次离开时有一把没等到
        if (session.value.lastThrow?.decided == false) random.draw()
        random.keys.collect { key -> session.update { it.decided(DiceKey(key)::next) } }
    }

    val state: StateFlow<DiceUiState> =
        combine(session, listening, deciding) { s, _, _ -> s }.stateInScreen(viewModelScope, session.value)

    internal fun onShake(event: ShakeEvent) {
        when (event) {
            ShakeEvent.Started -> session.update { it.shaking() }
            is ShakeEvent.Knock -> if (session.value.phase == DicePhase.SHAKING) _knocks.tryEmit(event.hard)
            // 摇到一半清空、换了骰子以后迟到的结束不算
            is ShakeEvent.Ended -> if (session.value.phase == DicePhase.SHAKING) fling(null, DiceMath.strength(event.intensity))
            ShakeEvent.Cancelled -> session.update { it.shakeCancelled() }
        }
    }

    /** 「掷」。滚着的时候再点，从现在的样子接着重新掷。 */
    fun roll() = fling(null, 1f)

    /** 手指在盘里甩了一下，或者摇完了。 */
    fun fling(angle: Float?, strength: Float) {
        session.update { it.thrown(angle, strength.coerceIn(1f, DiceMath.MAX_STRENGTH)) }
        if (session.value.lastThrow?.decided == false) viewModelScope.launch { random.draw() }
    }

    /** 第 [number] 把看着停住了。 */
    fun onStopped(number: Int) {
        quietUntilNanos = clock() + ShakeDetector.HOLDOFF_NANOS
        session.update { it.stopped(number) }
    }

    fun add(kind: DieKind) = changeDice { it.add(kind) }

    fun remove(id: Int) = changeDice { it.remove(id) }

    fun clear() {
        changeDice { it.cleared() }
        options.put(OptionKey.MODIFIER, 0)
    }

    fun undo() {
        changeDice { it.undone() }
        options.put(OptionKey.MODIFIER, session.value.modifier)
    }

    fun toggleHeld(id: Int) = session.update { it.toggleHeld(id) }

    fun changeModifier(delta: Int) {
        session.update { it.changeModifier(delta) }
        options.put(OptionKey.MODIFIER, session.value.modifier)
    }

    fun select(pick: DicePick) {
        session.update { it.copy(pick = pick) }
        options.put(OptionKey.PICK, pick)
    }

    override fun onCleared() = random.wipe()

    private fun changeDice(change: (DiceUiState) -> DiceUiState) {
        session.update(change)
        options.write(OptionKey.DICE, session.value.savedDice())
    }
}
