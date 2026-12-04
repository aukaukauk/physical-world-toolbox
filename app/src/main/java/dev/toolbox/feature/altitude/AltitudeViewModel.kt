package dev.toolbox.feature.altitude

import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 参考气压从哪来。 */
enum class ReferenceKind { STANDARD, MANUAL, KNOWN_ALTITUDE, GNSS }

/**
 * 海平面参考气压。
 *
 * @property altitudeMeters 按海拔校准时用的海拔（已知海拔或卫星海拔）。
 * @property accuracyMeters 卫星海拔的精度（系统给的估计）；没有时为 null。
 */
data class Reference(
    val qnhHpa: Double = BaroMath.STANDARD_HPA,
    val kind: ReferenceKind = ReferenceKind.STANDARD,
    val altitudeMeters: Double? = null,
    val accuracyMeters: Float? = null,
)

/** 校准没成功的原因。 */
enum class CalibrationError {
    NO_PRESSURE,
    INVALID_ALTITUDE,
    OUT_OF_RANGE,
    NO_PERMISSION,
    GNSS_TIMEOUT,

    /** 等卫星海拔时离开了页面（退后台、锁屏、打开了别的页面），已取消。 */
    GNSS_INTERRUPTED,
    NEEDS_ANDROID_14,
}

/** 按海拔校准的进度。 */
sealed interface CalibrationStatus {
    data object Idle : CalibrationStatus

    /** 在等卫星定位给出海拔。 */
    data object WaitingForGnss : CalibrationStatus

    /** @property qnhHpa 算出来但超出范围的参考气压（[CalibrationError.OUT_OF_RANGE] 时）。 */
    data class Failed(val error: CalibrationError, val qnhHpa: Double? = null) : CalibrationStatus
}

/**
 * 海拔与气压趋势的界面状态（纯数据）。
 *
 * @property pressureHpa 平滑后的气压；还没有读数时为 null。
 * @property altitudeMeters 按 [reference] 换算的气压高度。
 * @property relativeMeters 相对起点（打开页面或上次归零时）的高度变化，按标准大气算，和参考气压无关。
 * @property trendWindow 趋势曲线的时间窗；[trendChangeHpa] 是窗内最早到最新的气压变化，不到两个点时为 null。
 * @property gnssCalibrationSupported 卫星海拔校准可用：有卫星定位，且系统能给出海拔（Android 14 起）。
 */
data class AltitudeUiState(
    val barometerPresent: Boolean = true,
    val gnssCalibrationSupported: Boolean = true,
    val gnssPresent: Boolean = true,
    val pressureHpa: Double? = null,
    val altitudeMeters: Double? = null,
    val reference: Reference = Reference(),
    val relativeMeters: Double? = null,
    val floors: Int? = null,
    val verticalMps: Double? = null,
    val trendWindow: TrendWindow = TrendWindow.MIN_10,
    val trendChangeHpa: Double? = null,
    val calibration: CalibrationStatus = CalibrationStatus.Idle,
)

/**
 * 海拔与气压趋势。只用气压计，不需要权限：页面收集 [state] 时订阅气压计，离开页面或退到后台时由数据源注销。
 * 用卫星海拔校准时才临时订阅卫星定位（页面先确认精确位置权限），拿到海拔、超时或页面不在前台（[onPageHidden]）就退订。
 *
 * 趋势曲线、起点、参考气压都存在 ViewModel 里：退到后台再回来接着记（中间断开），离开这一页就没了。
 * 要留下数据用 [recorder] 录制：录下的记录在首页「记录」页签里（见 [AltitudeRecording]）。
 */
class AltitudeViewModel(
    private val pressure: SensorSource?,
    private val location: LocationSource,
    gnssPresent: Boolean,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel() {

    /**
     * 录制：气压计每来一条读数记一行（相邻两行至少隔 [AltitudeRecording.MIN_ROW_INTERVAL_NANOS]，每秒最多约 100 行），
     * 时间戳用读数自带的 `elapsedRealtimeNanos`。参考气压每行都记，所以录制中照样可以校准。
     * 离开页面（[onCleared]、页面的 `StopRecordingWhenHidden`）停止并保存。
     */
    val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 只在收气压的协程里用（录制器会复制）
    private val row = DoubleArray(AltitudeRecording.COLUMNS.size)
    private var lastRowNanos: Long? = null

    private val gnssSupported = gnssPresent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    private val baseState = AltitudeUiState(
        barometerPresent = pressure != null,
        gnssCalibrationSupported = gnssSupported,
        gnssPresent = gnssPresent,
    )

    private data class Controls(
        val reference: Reference = Reference(),
        val calibration: CalibrationStatus = CalibrationStatus.Idle,
        val resets: Int = 0,
    )

    private val controls = MutableStateFlow(Controls())
    private var gnssJob: Job? = null

    init {
        // 气压计读不到数了（系统拒绝注册……）：再录下去只是空白，停止并保存已经录下的
        pressure?.let { source ->
            viewModelScope.launch {
                source.status.collect { if (it is SensorStatus.Unavailable) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
    }

    // ── 趋势 ──
    // 在收气压的协程里写、在那里取快照，加锁是因为 ViewModel 跨多次订阅复用它
    private val trendData = PressureTrend()
    private val trendState = MutableStateFlow(TrendSnapshot.EMPTY)

    /** 趋势曲线的快照，约每秒更新一次（只在页面收集 [state] 时更新）。 */
    val trend: StateFlow<TrendSnapshot> = trendState.asStateFlow()

    /** 一帧的原始结果：平滑后的气压、垂直速度。 */
    private class Frame(val pressureHpa: Double, val verticalMps: Double?)

    // 每条读数都进滤波器、趋势和垂直速度（在 Default 上），界面每秒最多刷新 10 次
    private val frames: Flow<Frame?> = pressure?.let { source ->
        flow<Frame?> {
            val filter = OneEuroFilter(Smoothing.PRESSURE)
            val estimator = VerticalSpeedEstimator()
            var lastTrendNanos: Long? = null
            source.readings.collect { r ->
                val p = r.x
                if (!p.isFinite() || p <= 0f) return@collect
                val now = System.nanoTime()
                val smoothed = filter.update(p, now)?.at(now) ?: return@collect
                val snapshot = synchronized(trendData) {
                    trendData.add(r.timestampNanos, p)
                    // 第一条、时间倒退、或离上次快照满一秒时取快照
                    val last = lastTrendNanos
                    if (last == null || r.timestampNanos < last || r.timestampNanos - last >= TREND_REFRESH_NANOS) {
                        lastTrendNanos = r.timestampNanos
                        trendData.snapshot()
                    } else {
                        null
                    }
                }
                if (snapshot != null) trendState.value = snapshot
                val altitude = BaroMath.altitude(p.toDouble())
                val vertical = if (altitude != null) estimator.update(r.timestampNanos, altitude) else estimator.value
                if (recorder.isRecording && AltitudeRecording.due(lastRowNanos, r.timestampNanos)) {
                    lastRowNanos = r.timestampNanos
                    AltitudeRecording.fill(row, p.toDouble(), controls.value.reference.qnhHpa, vertical)
                    recorder.append(row, r.timestampNanos)
                }
                emit(Frame(smoothed.toDouble(), vertical))
            }
        }
            .flowOn(Dispatchers.Default)
            .perFrame(maxHz = LIST_REFRESH_HZ)
            .onStart { emit(null) }
    } ?: flowOf(null)

    // 下面这些只在 combine 里（一个协程，依次执行）读写
    private var startAltitude: Double? = null
    private var appliedResets = 0
    private val floorCounter = FloorCounter()
    private val altitudeDisplay = DisplayHysteresis(step = 0.1f)
    private val pressureDisplay = DisplayHysteresis(step = 0.1f)
    private val relativeDisplay = DisplayHysteresis(step = 0.1f)

    /** 最近一次平滑后的气压（未取整），校准用。combine 里写、主线程读。 */
    @Volatile
    private var latestPressure: Double? = null

    val state: StateFlow<AltitudeUiState> =
        combine(frames, trendState, controls) { frame, trend, c -> build(frame, trend, c) }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, baseState)

    private fun build(frame: Frame?, trend: TrendSnapshot, c: Controls): AltitudeUiState {
        if (c.resets != appliedResets) {
            appliedResets = c.resets
            startAltitude = null
            floorCounter.reset()
        }
        val window = TrendWindow.forSpan(trend.spanMillis)
        val change = PressureTrend.change(trend, window.millis)?.first?.toDouble()
        val p = frame?.pressureHpa
        if (p != null) latestPressure = p
        val standardAltitude = p?.let { BaroMath.altitude(it) }
        if (startAltitude == null && standardAltitude != null) startAltitude = standardAltitude
        val relative = standardAltitude?.let { h -> startAltitude?.let { h - it } }
        val floors = relative?.let(floorCounter::update)
        return baseState.copy(
            pressureHpa = p?.let { pressureDisplay.apply(it.toFloat()).toDouble() },
            altitudeMeters = p?.let { BaroMath.altitude(it, c.reference.qnhHpa) }?.let { altitudeDisplay.apply(it.toFloat()).toDouble() },
            reference = c.reference,
            relativeMeters = relative?.let { relativeDisplay.apply(it.toFloat()).toDouble() },
            floors = floors,
            verticalMps = frame?.verticalMps,
            trendWindow = window,
            trendChangeHpa = change,
            calibration = c.calibration,
        )
    }

    // ── 参考气压 ──

    fun increaseReference() = setManual(BaroMath.stepUp(controls.value.reference.qnhHpa))

    fun decreaseReference() = setManual(BaroMath.stepDown(controls.value.reference.qnhHpa))

    private fun setManual(qnh: Double) {
        gnssJob?.cancel()
        controls.update { it.copy(reference = Reference(qnh, ReferenceKind.MANUAL), calibration = CalibrationStatus.Idle) }
    }

    fun resetToStandard() {
        gnssJob?.cancel()
        controls.update { it.copy(reference = Reference(), calibration = CalibrationStatus.Idle) }
    }

    /** 按输入的已知海拔校准。 */
    fun calibrateWithAltitude(meters: Double?) {
        gnssJob?.cancel()
        if (meters == null || !AltitudeLogic.isPlausibleAltitude(meters)) {
            fail(CalibrationError.INVALID_ALTITUDE)
            return
        }
        applyAltitude(meters, ReferenceKind.KNOWN_ALTITUDE, accuracy = null)
    }

    /**
     * 用卫星定位的海拔（海平面高，不是椭球高）校准：等最多 [GNSS_TIMEOUT_MILLIS]，取前 [GNSS_SAMPLES] 次定位的中位数。
     * 页面先确认精确位置权限和定位开关再调用。再调用一次（正在等时）就取消。
     */
    fun calibrateWithGnss() {
        if (gnssJob?.isActive == true) {
            gnssJob?.cancel()
            controls.update { it.copy(calibration = CalibrationStatus.Idle) }
            return
        }
        if (!gnssSupported) {
            fail(CalibrationError.NEEDS_ANDROID_14)
            return
        }
        controls.update { it.copy(calibration = CalibrationStatus.WaitingForGnss) }
        gnssJob = viewModelScope.launch {
            val start = SystemClock.elapsedRealtimeNanos()
            val samples = withTimeoutOrNull(GNSS_TIMEOUT_MILLIS) {
                location.gnssLocations
                    .filter { it.timestampNanos >= start && it.mslAltitudeMeters != null }
                    .take(GNSS_SAMPLES)
                    .toList()
            }
            val msl = samples?.let { s -> AltitudeLogic.median(s.mapNotNull { it.mslAltitudeMeters }) }
            if (msl == null) {
                fail(CalibrationError.GNSS_TIMEOUT)
            } else {
                applyAltitude(msl, ReferenceKind.GNSS, samples.orEmpty().mapNotNull { it.mslAltitudeAccuracyMeters }.minOrNull())
            }
        }
    }

    /**
     * 页面不在前台了（退到后台、锁屏、被别的页面盖住）：正在等卫星海拔就取消，状态写「已中断」。
     * 退到后台时数据源已经关了定位，再等下去只会在回来后显示成超时；被别的页面盖住时也不该接着要 GPS。
     * 配置变化重建页面时不调用。
     */
    fun onPageHidden() {
        if (gnssJob?.isActive != true) return
        gnssJob?.cancel()
        fail(CalibrationError.GNSS_INTERRUPTED)
    }

    /** 页面申请精确位置权限没成功（或定位没打开）时调用。 */
    fun onGnssPermissionDenied() = fail(CalibrationError.NO_PERMISSION)

    private fun applyAltitude(meters: Double, kind: ReferenceKind, accuracy: Float?) {
        // 用平滑后、没有按显示取整的气压（界面状态里的按 0.1 hPa 取整过，差 0.05 hPa 就是 0.4 m）
        val p = latestPressure
        if (p == null) {
            fail(CalibrationError.NO_PRESSURE)
            return
        }
        val qnh = BaroMath.seaLevelPressure(p, meters)
        if (qnh == null || !BaroMath.isPlausibleQnh(qnh)) {
            fail(CalibrationError.OUT_OF_RANGE, qnh)
            return
        }
        controls.update { it.copy(reference = Reference(qnh, kind, meters, accuracy), calibration = CalibrationStatus.Idle) }
    }

    private fun fail(error: CalibrationError, qnh: Double? = null) =
        controls.update { it.copy(calibration = CalibrationStatus.Failed(error, qnh)) }

    /** 起点归零：相对高度、楼层变化从现在重新算。 */
    fun resetStart() = controls.update { it.copy(resets = it.resets + 1) }

    // ── 录制 ──

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.ALTITUDE_PRESSURE, toolName, AltitudeRecording.COLUMNS, sourceKey = AltitudeRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override fun onCleared() {
        recorder.close()
    }

    companion object {
        const val GNSS_TIMEOUT_MILLIS = 90_000L
        const val GNSS_SAMPLES = 5
        private const val TREND_REFRESH_NANOS = 1_000_000_000L
    }
}

/**
 * 海拔页录什么：气压计每条读数一行。
 *
 * - 气压是气压计的原始读数（没有经过页面上的平滑），海拔由这条读数按当时的参考气压换算。
 * - 参考气压每行都记：录制中校准、手动调整参考气压都照常可用，换算出的海拔在那一行之后跟着变，看这一列就知道为什么。
 * - 垂直速度按标准大气算（和参考气压无关），估计器还没稳定时留空。
 * - 「相对起点」「楼层变化」不录：它们依赖页面上可以随时归零的起点，录下来会在归零处断开；
 *   需要时用海拔一列减去想要的起点即可（参考气压不变的一段里）。
 */
internal object AltitudeRecording {
    /** 数据源：气压计。 */
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.PRESSURE).encode()

    val COLUMNS = listOf(
        RecordColumn("pressure", "气压（气压计原始读数）", "hPa"),
        RecordColumn("altitude", "气压高度（按参考气压换算）", "m"),
        RecordColumn("reference", "海平面参考气压", "hPa"),
        RecordColumn("vertical_speed", "垂直速度（标准大气，向上为正）", "m/s"),
    )

    /** 相邻两行至少隔 10 ms（每秒最多约 100 行）；同一时刻重发的读数（精度变化时）也就跳过了。 */
    const val MIN_ROW_INTERVAL_NANOS = 10_000_000L

    /** 这条读数要不要记一行：第一行、时间倒退（重新订阅）、或离上一行满 [MIN_ROW_INTERVAL_NANOS]。 */
    fun due(lastNanos: Long?, nanos: Long): Boolean =
        lastNanos == null || nanos < lastNanos || nanos - lastNanos >= MIN_ROW_INTERVAL_NANOS

    /** 按 [COLUMNS] 的顺序填一行；算不出来的格子是 NaN（CSV 里留空）。 */
    fun fill(row: DoubleArray, pressureHpa: Double, qnhHpa: Double, verticalMps: Double?) {
        val p = pressureHpa.takeIf { it.isFinite() && it > 0 }
        row[0] = p ?: Double.NaN
        row[1] = p?.let { BaroMath.altitude(it, qnhHpa) }?.takeIf { it.isFinite() } ?: Double.NaN
        row[2] = qnhHpa.takeIf { it.isFinite() } ?: Double.NaN
        row[3] = verticalMps?.takeIf { it.isFinite() } ?: Double.NaN
    }
}
