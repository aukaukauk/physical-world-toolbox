package dev.toolbox.feature.sextant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuroVector
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 六分仪读的是哪个传感器。 */
enum class SextantSensor { GRAVITY, ACCELEROMETER, NONE }

/** 和定位对照进行到哪了。 */
enum class ReferenceStatus { OFF, LOCATING, READY, FAILED }

/**
 * 六分仪页面的状态，每秒最多刷新 60 次。
 *
 * @property liveAltitude 当前瞄准线的仰角（平滑过、最后一位带回差，度）；还没有读数时为 null。记下以后停在那一刻。
 * @property recorded 记下来的仰角；没记时纬度跟着手机走。
 * @property declination 太阳赤纬（度），进页面和每次记录时按当时的时间算。
 * @property waitingForReading 重测或换天体后还没有新读数。过渡期间可保留上次显示，但不能当作新结果。
 * @property referenceLatitude 定位给的纬度（度，北正南负），只在用户点了「对照定位」并拿到位置后有。
 */
data class SextantUiState(
    val sensor: SextantSensor = SextantSensor.GRAVITY,
    val target: SextantTarget = SextantTarget.POLARIS,
    val sunSide: SunSide = SunSide.SOUTH,
    val liveAltitude: Float? = null,
    val recorded: Float? = null,
    val declination: Float = 0f,
    val reference: ReferenceStatus = ReferenceStatus.OFF,
    val referenceLatitude: Float? = null,
    val waitingForReading: Boolean = false,
) {
    /** 仰角：记下来的，或者正在瞄的。 */
    val altitude: Float? get() = recorded ?: liveAltitude

    /** 纬度（度，北正南负）；算不出来（没有读数、天体在地平线以下、结果超出两极）时为 null。 */
    val latitude: Float?
        get() {
            val h = altitude ?: return null
            return when (target) {
                SextantTarget.POLARIS -> SextantMath.latitudeFromPolaris(h)
                SextantTarget.NOON_SUN -> SextantMath.latitudeFromNoonSun(h, declination, sunSide)
            }
        }

    /** 算出的纬度减定位的纬度（度）；两个都有时才有。 */
    val difference: Float?
        get() {
            val mine = latitude ?: return null
            val theirs = referenceLatitude ?: return null
            return mine - theirs
        }

    /** 能按主按钮：重测随时可以，记录要有读数。 */
    val canRecord: Boolean get() = recorded != null || liveAltitude != null && !waitingForReading

    /** 决定版式的部分：正在瞄的仰角只留下有没有（有就写成 0），怎么跳都不算变。页面按它重组，数字由写它们的地方自己读。 */
    internal val frame: SextantUiState get() = copy(liveAltitude = liveAltitude?.let { 0f })
}

/**
 * 电子六分仪：重力传感器（没有时用加速度计）算瞄准线的仰角，再由北极星或正午太阳的仰角算纬度。
 * 读数照水平仪的写法：每条读数都进 One Euro（[Smoothing.GRAVITY]），按帧发出；另外留着最近几秒的原始读数，
 * 记录时用按下之前那 0.5 秒的平均值，不用按下那一下（手指会把手机压歪）。
 *
 * @param locate 取一次大致位置的纬度（度）；拿不到时为 null。只在用户点「对照定位」后调用，结果只留在内存里。
 * @param now 现在的时间（毫秒），算太阳赤纬用。
 */
class SextantViewModel(
    sources: DataSources,
    private val locate: suspend () -> Double? = { sources.location.currentApproximate()?.latitude },
    private val now: () -> Long = System::currentTimeMillis,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val sensorKind: SextantSensor = when {
        sources.sensor(DataSourceId.GRAVITY) != null -> SextantSensor.GRAVITY
        sources.sensor(DataSourceId.ACCELEROMETER) != null -> SextantSensor.ACCELEROMETER
        else -> SextantSensor.NONE
    }
    private val source = when (sensorKind) {
        SextantSensor.GRAVITY -> sources.sensor(DataSourceId.GRAVITY)
        SextantSensor.ACCELEROMETER -> sources.sensor(DataSourceId.ACCELEROMETER)
        SextantSensor.NONE -> null
    }

    /** 每次重新瞄准都从空的窗口开始。旧订阅即使正在退场也只能写自己的窗口。 */
    private class Aim {
        val buffer = GravityBuffer()

        @Volatile
        var latest: SmoothedFrame<OneEuroVectorState>? = null
    }

    private data class Controls(
        val aim: Aim = Aim(),
        val target: SextantTarget = SextantTarget.POLARIS,
        val sunSide: SunSide = SunSide.SOUTH,
        val recorded: Float? = null,
        val declination: Float = 0f,
        val reference: ReferenceStatus = ReferenceStatus.OFF,
        val referenceLatitude: Float? = null,
    )

    private val controls = MutableStateFlow(
        Controls(
            target = options.choice(OptionKey.TARGET, SextantTarget.POLARIS),
            sunSide = options.choice(OptionKey.SIDE, SunSide.SOUTH),
            declination = SextantMath.sunDeclination(now()),
        ),
    )
    private var locateJob: Job? = null

    /** 文字最后一位（0.1°）的回差，只在文字那一路（单个收集者）里用。 */
    private val steadyText = DisplayHysteresis(TENTH_DEGREE)

    // 记下后停传感器。重测时保留旧显示到第一份真读数到达，不能把旧显示当作新的记录。
    @OptIn(ExperimentalCoroutinesApi::class)
    private val frames = controls.map { it.aim to (it.recorded != null) }
        .distinctUntilChanged()
        .flatMapLatest { (aim, recorded) ->
            if (recorded) {
                aim.latest?.let { flowOf(it) } ?: emptyFlow()
            } else {
                (source?.readings ?: emptyFlow())
                    .onEach { aim.buffer.add(System.nanoTime(), it.values) }
                    .smoothPerFrame(oneEuroVector<SensorReading>(Smoothing.GRAVITY, maxSize = 3) { it.values })
                    .onEach { aim.latest = it }
            }
        }

    val state: StateFlow<SextantUiState> =
        combine(
            frames.map<SmoothedFrame<OneEuroVectorState>, SmoothedFrame<OneEuroVectorState>?> { it }.onStart { emit(null) },
            controls,
        ) { frame, c ->
            val live = frame?.let { SextantMath.altitude(it.state.at(it.nanos), c.target) }?.let(steadyText::apply)
            SextantUiState(
                sensorKind, c.target, c.sunSide, live, c.recorded, c.declination, c.reference, c.referenceLatitude,
                waitingForReading = c.aim.latest == null,
            )
        }.stateInScreenWhenChanged(
            viewModelScope,
            controls.value.let { SextantUiState(sensor = sensorKind, target = it.target, sunSide = it.sunSide, declination = it.declination) },
        )

    /** 换天体。两种瞄准方式不一样，记下的仰角作废。 */
    fun selectTarget(target: SextantTarget) {
        controls.update { if (it.target == target) it else it.copy(target = target, recorded = null, aim = Aim()) }
        options.put(OptionKey.TARGET, target)
    }

    /** 正午太阳在南边还是北边。记下的仰角照样有效，只是换一个公式。 */
    fun selectSunSide(side: SunSide) {
        controls.update { it.copy(sunSide = side) }
        options.put(OptionKey.SIDE, side)
    }

    /**
     * 主按钮：记下仰角；已经记了再按是重测。
     *
     * @param pressNanos 手指按下按钮的时刻（`System.nanoTime()`）；读屏双击这类没有按下的点击传 null，按现在算。
     */
    fun primary(pressNanos: Long?) {
        val c = controls.value
        if (c.recorded != null) {
            controls.update { it.copy(recorded = null, aim = Aim()) }
            return
        }
        val altitude = steadyBefore(pressNanos ?: System.nanoTime(), c) ?: return
        val declination = SextantMath.sunDeclination(now())
        controls.update { it.copy(recorded = altitude, declination = declination) }
    }

    /** 「对照定位」：取一次大致位置，把它的纬度放在旁边比一比。权限由页面先申请好。 */
    fun compare() {
        if (locateJob?.isActive == true) return
        controls.update { it.copy(reference = ReferenceStatus.LOCATING, referenceLatitude = null) }
        locateJob = viewModelScope.launch {
            val latitude = locate()
            controls.update {
                if (latitude == null) {
                    it.copy(reference = ReferenceStatus.FAILED, referenceLatitude = null)
                } else {
                    it.copy(reference = ReferenceStatus.READY, referenceLatitude = latitude.toFloat())
                }
            }
        }
    }

    /** 「不对照」：收起定位纬度，位置不再留着。 */
    fun stopComparing() {
        locateJob?.cancel()
        controls.update { it.copy(reference = ReferenceStatus.OFF, referenceLatitude = null) }
    }

    private fun steadyBefore(pressNanos: Long, session: Controls): Float? {
        val latest = session.aim.latest ?: return null
        val to = pressNanos - PRESS_GUARD_NANOS
        val from = to - WINDOW_NANOS
        val samples = session.aim.buffer.snapshot(from, to)
        return SextantMath.steadyAltitude(samples, from, to, session.target)
            ?: SextantMath.altitude(latest.state.at(latest.nanos), session.target)
    }

    private companion object {
        const val TENTH_DEGREE = 0.1f

        /** 取按下之前多长一段的平均（纳秒）。 */
        const val WINDOW_NANOS = 500_000_000L

        /** 按下前这一点点也不要：手指快碰到屏幕时手已经在动。 */
        const val PRESS_GUARD_NANOS = 30_000_000L
    }
}
