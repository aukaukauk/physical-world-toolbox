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
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.stateInScreen
import java.security.SecureRandom
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * 物理骰子。页面可见时按默认 60 Hz 订阅加速度计，读数在 Default 线程上喂给 [ShakeDetector]，
 * 摇动事件回到主线程交给 [DiceRoller] 排节奏。结果只由 [SecureRandom] 决定，传感器读数不参与。
 * 历史只留在 ViewModel 里，离开页面即清。
 */
class DiceViewModel(
    sources: DataSources,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    private val source = sources.sensor(DataSourceId.ACCELEROMETER)

    /** 默认实例：不阻塞，`nextInt(bound)` 本身无偏。 */
    private val secureRandom = SecureRandom()

    /** 出结果后这个时刻之前不认新的摇动；主线程写、读数线程读，和读数时间戳同一个时钟。 */
    @Volatile
    private var quietUntilNanos = Long.MIN_VALUE

    private val roller = DiceRoller(
        scope = viewModelScope,
        secureRandom = secureRandom::nextInt,
        // 乱跳的数只是动画，用普通随机数
        animationRandom = { bound -> Random.nextInt(bound) },
        onSettled = { quietUntilNanos = clock() + ShakeDetector.HOLDOFF_NANOS },
        initial = DiceSession(
            kind = options.choice(OptionKey.KIND, DieKind.D6),
            count = options.int(OptionKey.COUNT, default = 1, range = 1..DiceMath.MAX_COUNT),
        ),
    )

    /** 订阅读数、把摇动事件交给 [roller]；本身只发一个占位值，让它能和别的状态合在一起随页面开关。 */
    private val listening: Flow<Unit> = flow {
        emit(Unit)
        val s = source ?: return@flow
        try {
            shakeEvents(s).collect { roller.onShake(it) }
        } finally {
            roller.sensorStopped()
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
    }.flowOn(Dispatchers.Default)

    private val sensorFailed: Flow<Boolean> =
        (source?.status ?: flowOf(SensorStatus.Idle)).map { it is SensorStatus.Unavailable }.distinctUntilChanged()

    val state: StateFlow<DiceUiState> = combine(roller.session, sensorFailed, listening) { session, failed, _ ->
        DiceUiState.from(session, available = source != null, sensorFailed = failed)
    }.stateInScreen(viewModelScope, DiceUiState.from(roller.session.value, available = source != null, sensorFailed = false))

    /** 出结果的那一刻（确认触感用）；页面不在前台时出的不会补发。 */
    val settled: Flow<Unit> = roller.settled

    fun setReducedMotion(reduced: Boolean) = roller.setReducedMotion(reduced)

    /** 「掷一次」。 */
    fun roll() {
        if (source == null) return
        roller.rollNow()
    }

    fun selectKind(index: Int) {
        val kind = DieKind.entries.getOrNull(index) ?: return
        roller.selectKind(kind)
        options.put(OptionKey.KIND, kind)
    }

    fun changeCount(delta: Int) {
        roller.changeCount(delta)
        options.put(OptionKey.COUNT, roller.session.value.count)
    }

    fun clear() = roller.clear()
}
