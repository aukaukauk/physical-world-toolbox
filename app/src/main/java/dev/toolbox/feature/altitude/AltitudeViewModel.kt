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
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.source.TimerFrameClock
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreenWhenChanged
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
 * @property boilingCelsius 水在这个气压下的沸点；[oxygenPercent] 是相对标准海平面的含氧量。都只看实际气压，和参考气压无关。
 * @property referenceErrorMeters 按现在的参考气压换算，海拔大约会差多少米（[Reference.errorMeters]，取整，免得每次刷新都算作变了）。
 * @property trendWindow 读屏里说的「最近多久」，曲线本身的横轴是连续变长的（[TrendSnapshot.windowMillis]）；[trendChangeHpa] 是窗内最早到最新的气压变化，取到 0.1 hPa，不到两个点时为 null（见 [TrendNote]）。
 * @property gnssCalibrationSupported 卫星海拔校准可用：有卫星定位，且系统能给出海拔（Android 14 起）。
 */
data class AltitudeUiState(
    val barometerPresent: Boolean = true,
    val gnssCalibrationSupported: Boolean = true,
    val gnssPresent: Boolean = true,
    val pressureHpa: Double? = null,
    val altitudeMeters: Double? = null,
    val reference: Reference = Reference(),
    val referenceErrorMeters: Int = Reference.STANDARD_ERROR_METERS.toInt(),
    val boilingCelsius: Double? = null,
    val oxygenPercent: Double? = null,
    val trendWindow: TrendWindow = TrendWindow.MIN_1,
    val trendChangeHpa: Double? = null,
    val calibration: CalibrationStatus = CalibrationStatus.Idle,
)

/**
 * 海拔与气压趋势。只用气压计，不需要权限：页面收集 [state] 时订阅气压计，离开页面或退到后台时由数据源注销。
 *
 * 参考气压：没校准时只能用标准大气，天气好坏会让海拔差一百米上下。所以已经有精确位置权限时，页面开着就自动用卫星海拔校准
 * （[autoCalibrate]），校准的结果记在 [ReferenceStore] 里，下次打开接着用，时间久了、有更准的就换掉。
 * 手动点「用卫星海拔校准」时才申请权限，拿到海拔、超时或页面不在前台（[onPageHidden]）就退订。
 *
 * 趋势曲线存在 ViewModel 里：退到后台再回来接着记（中间断开），离开这一页就没了。
 * 要留下数据用 [recorder] 录制：录下的记录在首页「记录」页签里（见 [AltitudeRecording]）。
 */
class AltitudeViewModel(
    private val pressure: SensorSource?,
    private val location: LocationSource,
    gnssPresent: Boolean,
    private val referenceStore: ReferenceStore,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    /**
     * 录制：气压计每来一条读数记一行（相邻两行至少隔 [AltitudeRecording.MIN_ROW_INTERVAL_NANOS]，每秒最多约 100 行），
     * 时间戳用读数自带的 `elapsedRealtimeNanos`。参考气压每行都记，所以录制中照样可以校准。
     * 离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(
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

    /**
     * @property loaded 上次的校准读回来了（或确定没有）。读回来之前不给海拔，免得先闪一下没校准的数。
     * @property chosenByUser 这次打开后用户自己填过海拔、调过参考气压或恢复了标准大气：不再自动改它。
     */
    private data class Controls(
        val loaded: Boolean = false,
        val chosenByUser: Boolean = false,
        val reference: Reference = Reference(),
        val calibration: CalibrationStatus = CalibrationStatus.Idle,
    )

    private val controls = MutableStateFlow(Controls())
    private var gnssJob: Job? = null

    init {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { referenceStore.load() }?.takeIf { !it.isOutdated(System.currentTimeMillis()) }
            controls.update {
                // 读回来之前用户已经动过的，以用户的为准
                if (saved != null && it.reference.kind == ReferenceKind.STANDARD && !it.chosenByUser) {
                    it.copy(loaded = true, reference = saved)
                } else {
                    it.copy(loaded = true)
                }
            }
        }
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

    /** 趋势曲线的快照，刚开始每条读数更新一次，越往后越慢（[PressureTrend.refreshNanos]）。只在页面收集 [state] 时更新。 */
    val trend: StateFlow<TrendSnapshot> = trendState.asStateFlow()

    // 平滑后的气压。每条读数都进滤波器、趋势和垂直速度（录制用；就在传感器线程上），界面每秒最多刷新 10 次
    private val frames: Flow<Double?> = pressure?.let { source ->
        flow<Double?> {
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
                    // 第一条、时间倒退、或离上次快照够久时取快照
                    val last = lastTrendNanos
                    val interval = PressureTrend.refreshNanos(trendState.value.spanMillis)
                    if (last == null || r.timestampNanos < last || r.timestampNanos - last >= interval) {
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
                emit(smoothed.toDouble())
            }
        }
            .flowOn(SensorThread.dispatcher)
            .perFrame(TimerFrameClock, LIST_REFRESH_HZ)
            .onStart { emit(null) }
    } ?: flowOf(null)

    // 下面这些只在 combine 里（一个协程，依次执行）读写
    private val altitudeDisplay = DisplayHysteresis(step = 0.1f)
    private val pressureDisplay = DisplayHysteresis(step = 0.1f)
    private val boilingDisplay = DisplayHysteresis(step = 0.1f)
    private val oxygenDisplay = DisplayHysteresis(step = 1f)

    /** 最近一次平滑后的气压（未取整），校准用。combine 里写、主线程读。 */
    @Volatile
    private var latestPressure: Double? = null

    // 曲线的快照一秒来二十几份，界面状态里只要它的概括，没变就不重拼
    val state: StateFlow<AltitudeUiState> =
        combine(frames, trendState.map(TrendNote::of).distinctUntilChanged(), controls) { p, trend, c -> build(p, trend, c) }
            .stateInScreenWhenChanged(viewModelScope, baseState)

    private fun build(p: Double?, trend: TrendNote, c: Controls): AltitudeUiState {
        if (p != null) latestPressure = p
        return baseState.copy(
            pressureHpa = p?.let { pressureDisplay.apply(it.toFloat()).toDouble() },
            altitudeMeters = p?.takeIf { c.loaded }?.let { BaroMath.altitude(it, c.reference.qnhHpa) }?.let { altitudeDisplay.apply(it.toFloat()).toDouble() },
            reference = c.reference,
            referenceErrorMeters = c.reference.errorMeters(System.currentTimeMillis()).roundToInt(),
            boilingCelsius = p?.let(BaroMath::boilingPoint)?.let { boilingDisplay.apply(it.toFloat()).toDouble() },
            oxygenPercent = p?.let(BaroMath::relativeOxygen)?.let { oxygenDisplay.apply(it.toFloat()).toDouble() },
            trendWindow = trend.window,
            trendChangeHpa = trend.changeHpa,
            calibration = c.calibration,
        )
    }

    // ── 参考气压 ──

    fun increaseReference() = setManual(BaroMath.stepUp(controls.value.reference.qnhHpa))

    fun decreaseReference() = setManual(BaroMath.stepDown(controls.value.reference.qnhHpa))

    private fun setManual(qnh: Double) {
        gnssJob?.cancel()
        setReference(Reference(qnh, ReferenceKind.MANUAL, setAtMillis = System.currentTimeMillis()), chosenByUser = true)
    }

    private fun setReference(reference: Reference, chosenByUser: Boolean) {
        controls.update { it.copy(reference = reference, chosenByUser = chosenByUser, calibration = CalibrationStatus.Idle) }
        referenceStore.save(reference)
    }

    fun resetToStandard() {
        gnssJob?.cancel()
        setReference(Reference(), chosenByUser = true)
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
        val reference = Reference(qnh, kind, meters, accuracy, System.currentTimeMillis())
        setReference(reference, chosenByUser = kind != ReferenceKind.GNSS)
    }

    /**
     * 自动校准：页面在前台、精确位置权限和定位开关都有时调用，取消即停止听卫星。
     * 比现在的参考气压更准时才换上（[Reference.errorMeters]），精度够好、次数够多就结束。
     * 用户这次自己定过参考气压时不动它；录制中也不动，免得录下的海拔中间跳一截。
     *
     * 听了也用不上的时候不开着卫星定位：用户一定下参考气压就结束，不等下一次定位（室内可能一直没有）；录制中先停下，录完接着听。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun autoCalibrate() {
        if (!gnssSupported || controls.value.chosenByUser) return
        controls.first { it.loaded }
        val estimator = GnssReferenceEstimator()
        val finished = recorder.state.map { it.isActive }
            .distinctUntilChanged()
            .flatMapLatest { recording -> if (recording) emptyFlow() else freshFixes() }
            .filter { useFix(it, estimator) }
        merge(finished, controls.filter { it.chosenByUser }).first()
    }

    /** 从现在起的卫星定位；重放的旧定位、模拟位置不算。 */
    private fun freshFixes(): Flow<GnssLocation> = flow {
        val start = SystemClock.elapsedRealtimeNanos()
        emitAll(location.gnssLocations.filter { it.timestampNanos >= start && !it.isMock })
    }

    /** 自动校准收进一次定位，更准就换上。返回是不是够准了、不用再听。 */
    private fun useFix(fix: GnssLocation, estimator: GnssReferenceEstimator): Boolean {
        val now = controls.value
        if (now.chosenByUser) return true
        val msl = fix.mslAltitudeMeters
        val p = latestPressure
        if (msl == null || p == null) return false
        val (qnh, accuracy) = estimator.add(p, msl, fix.mslAltitudeAccuracyMeters ?: fix.verticalAccuracyMeters) ?: return false
        val waiting = recorder.state.value.isActive || now.calibration == CalibrationStatus.WaitingForGnss
        val nowMillis = System.currentTimeMillis()
        val error = now.reference.errorMeters(nowMillis)
        val done = estimator.isDone
        // 结束时用全部定位再定一次，只要不比现在的差
        if (!waiting && accuracy < if (done) error else error * AUTO_IMPROVEMENT) {
            setReference(Reference(qnh, ReferenceKind.GNSS, msl, accuracy, nowMillis), chosenByUser = false)
        }
        return done && !waiting
    }

    private fun fail(error: CalibrationError, qnh: Double? = null) =
        controls.update { it.copy(calibration = CalibrationStatus.Failed(error, qnh)) }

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

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    companion object {
        const val GNSS_TIMEOUT_MILLIS = 90_000L
        const val GNSS_SAMPLES = 5

        /** 误差至少小两成才自动换参考气压，不为一点点改善让海拔来回变。 */
        private const val AUTO_IMPROVEMENT = 0.8
    }
}

/**
 * 海拔页录什么：气压计每条读数一行。
 *
 * - 气压是气压计的原始读数（没有经过页面上的平滑），海拔由这条读数按当时的参考气压换算。
 * - 参考气压每行都记：录制中校准、手动调整参考气压都照常可用，换算出的海拔在那一行之后跟着变，看这一列就知道为什么。
 * - 垂直速度按标准大气算（和参考气压无关），估计器还没稳定时留空。
 * - 沸点和相对含氧量不录：都能由气压一列算出来。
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
