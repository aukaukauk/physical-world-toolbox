package dev.toolbox.feature.satpass

import android.content.ContentResolver
import android.hardware.GeomagneticField
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.attitude.Attitude
import dev.toolbox.feature.attitude.AttitudeSmoothed
import dev.toolbox.feature.attitude.AttitudeSmoother
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * 空间站过境。根数从剪贴板或文件来，存在本地；位置用一次性的大致位置（页面拿到权限、展开完以后调用 [setActive] 才去取）。
 * 预报在换星、换位置时和每 10 分钟重算一次；界面每秒刷新。离升起不到 10 分钟到落下之间才订阅旋转向量给指引。
 *
 * @param rotation 旋转向量传感器；本机没有时为 null，只少掉指引。
 * @param hasCompass 本机有磁力计（旋转向量的方位靠它）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SatPassViewModel(
    private val location: LocationSource,
    private val store: TleStore,
    private val rotation: SensorSource?,
    hasCompass: Boolean,
    private val resolver: ContentResolver,
) : ViewModel() {

    private val hasSensors = rotation != null && hasCompass

    private val place = MutableStateFlow<PlaceState>(PlaceState.Waiting)
    private val elements = MutableStateFlow(ElementSet())
    private val selectedRise = MutableStateFlow<Long?>(null)
    private val notice = MutableStateFlow<ShownNotice?>(null)
    private val declination = MutableStateFlow(0.0)

    // 下面两个 Job 只在主线程上读写
    private var locateJob: Job? = null
    private var noticeJob: Job? = null

    init {
        viewModelScope.launch {
            val stored = withContext(Dispatchers.IO) { store.load() }
            val parsed = stored?.let { s -> withContext(Dispatchers.Default) { TleParser.parse(s.text).elements } }.orEmpty()
            val loaded = ElementSet(loaded = true, all = parsed, selected = SatPassModel.selectionAfter(parsed, stored?.selected))
            // 读盘期间已经粘贴了新的：以新的为准
            elements.update { if (it.loaded) it else loaded }
        }
    }

    /** 权限和定位开关都到位、页面也展开完了：第一次时去取大致位置。之后位置留着，不重复定位。 */
    fun setActive(ready: Boolean) {
        if (ready) {
            if (place.value == PlaceState.Waiting) locate()
        } else if (place.value == PlaceState.Locating) {
            locateJob?.cancel()
            place.value = PlaceState.Waiting
        }
    }

    /** 上次没拿到位置，再试一次。 */
    fun retryLocation() = locate()

    private fun locate() {
        locateJob?.cancel()
        place.value = PlaceState.Locating
        locateJob = viewModelScope.launch {
            // 退到后台时数据源会注销这次请求，回到前台再接着定位
            val fix = location.currentApproximate()
            if (fix == null) {
                Log.i(TAG, "no location")
                place.value = PlaceState.Unavailable
                return@launch
            }
            Log.i(TAG, "located via ${fix.provider} ±${fix.accuracyMeters} m")
            val time = fix.timeMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
            declination.value = GeomagneticField(fix.latitude.toFloat(), fix.longitude.toFloat(), 0f, time).declination.toDouble()
            place.value = PlaceState.Located(fix.latitude, fix.longitude)
        }
    }

    /** 用户点了「粘贴根数」：[text] 是剪贴板里的文字，没有文字时为 null。 */
    fun paste(text: String?) {
        if (text.isNullOrBlank()) {
            show(ImportNotice.ClipboardEmpty)
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { TleParser.parse(text) }
            accept(result, truncated = false)
        }
    }

    /** 用户选了一个文件。最多读 [SatPassModel.MAX_FILE_BYTES]，按 UTF-8。 */
    fun import(uri: Uri) {
        viewModelScope.launch {
            val read = withContext(Dispatchers.IO) { readLimited(uri) }
            if (read == null) {
                show(ImportNotice.FileUnreadable)
                return@launch
            }
            val (bytes, truncated) = read
            val result = withContext(Dispatchers.Default) { TleParser.parse(SatPassModel.decode(bytes, truncated)) }
            accept(result, truncated)
        }
    }

    fun onPickerMissing() = show(ImportNotice.PickerMissing)

    fun onUrlCopied() = show(ImportNotice.UrlCopied)

    /** 换一颗星（[SatPassUiState.choices] 里的下标）。 */
    fun selectSatellite(index: Int) {
        val number = elements.value.choices.getOrNull(index)?.catalogNumber ?: return
        if (number == elements.value.current?.catalogNumber) return
        elements.update { it.copy(selected = number) }
        selectedRise.value = null
        viewModelScope.launch(Dispatchers.IO) { store.saveSelection(number) }
    }

    /** 点了列表里的一次过境（按升起时刻认）。 */
    fun selectPass(riseMillis: Long) {
        selectedRise.value = riseMillis
    }

    /** 清除全部根数。 */
    fun clear() {
        elements.value = ElementSet(loaded = true)
        selectedRise.value = null
        noticeJob?.cancel()
        notice.value = null
        viewModelScope.launch(Dispatchers.IO) { store.clear() }
    }

    private suspend fun accept(result: TleParseResult, truncated: Boolean) {
        if (result.elements.isEmpty()) {
            show(ImportNotice.Failed(result.problem ?: TleProblem.NoneFound))
            return
        }
        val selected = SatPassModel.selectionAfter(result.elements, elements.value.selected)
        elements.value = ElementSet(loaded = true, all = result.elements, selected = selected)
        selectedRise.value = null
        show(ImportNotice.Loaded(result.elements.size, result.dropped, result.skipped, result.problem, truncated))
        val text = SatPassModel.serialize(result.elements)
        withContext(Dispatchers.IO) { store.save(text, selected) }
    }

    private fun show(n: ImportNotice) {
        noticeJob?.cancel()
        notice.value = SatPassModel.nextNotice(notice.value, n)
        if (n.transient) {
            noticeJob = viewModelScope.launch {
                delay(NOTICE_MILLIS)
                notice.value = null
            }
        }
    }

    /** 读文件的前 [SatPassModel.MAX_FILE_BYTES] 字节；第二项为 true 表示后面还有、被截断了。读不了时为 null。 */
    private fun readLimited(uri: Uri): Pair<ByteArray, Boolean>? {
        val max = SatPassModel.MAX_FILE_BYTES
        return try {
            resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(CHUNK_BYTES)
                var total = 0
                while (total <= max) {
                    val n = input.read(chunk, 0, minOf(chunk.size, max + 1 - total))
                    if (n < 0) break
                    out.write(chunk, 0, n)
                    total += n
                }
                val bytes = out.toByteArray()
                if (bytes.size > max) bytes.copyOf(max) to true else bytes to false
            }
        } catch (e: IOException) {
            Log.w(TAG, "import failed", e)
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "import failed", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "import failed", e)
            null
        }
    }

    /** 每秒一次（对齐到整秒），只在页面收集状态时走。 */
    private val clock: SharedFlow<Long> = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            delay(1_000L - now % 1_000L)
        }
    }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    private data class ForecastKey(val tle: Tle, val latitude: Double, val longitude: Double)

    /** 换星、换位置时从头算（先报「正在计算」），之后每 10 分钟悄悄重算一次。 */
    private val forecast: SharedFlow<Forecast> =
        combine(place, elements) { p, e ->
            val tle = e.current
            if (p is PlaceState.Located && tle != null) ForecastKey(tle, p.latitude, p.longitude) else null
        }
            .distinctUntilChanged()
            .flatMapLatest { key ->
                if (key == null) {
                    flowOf(Forecast.None)
                } else {
                    flow {
                        while (true) {
                            emit(SatPassModel.forecast(key.tle, key.latitude, key.longitude, System.currentTimeMillis()))
                            delay(RECOMPUTE_MILLIS)
                        }
                    }.onStart { emit(Forecast.Computing) }
                }
            }
            .flowOn(Dispatchers.Default)
            .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 选中的那次过境此刻在不在「离升起不到 10 分钟到落下」之间：只在这段时间订阅姿态传感器。 */
    private val guiding: Flow<Boolean> =
        combine(forecast, selectedRise, clock) { f, rise, now ->
            val passes = (f as? Forecast.Ready)?.passes?.let { SatPassModel.upcoming(it, now) }.orEmpty()
            val phase = SatPassModel.selectPass(passes, rise)?.let { SatPassModel.phase(it, now) }
            phase == PassPhase.GUIDE || phase == PassPhase.IN_PROGRESS
        }.distinctUntilChanged()

    // 一次订阅（60 Hz）、一个平滑器：图上的圆环和指引文字共用同一份平滑结果
    private val attitudeFrames: SharedFlow<SmoothedFrame<AttitudeSmoothed>?> =
        guiding.flatMapLatest { on ->
            val source = rotation
            if (on && hasSensors && source != null) {
                source.readings.smoothPerFrame({ AttitudeSmoother() }).map<SmoothedFrame<AttitudeSmoothed>, SmoothedFrame<AttitudeSmoothed>?> { it }
            } else {
                flowOf(null)
            }
        }
            .flowOn(Dispatchers.Default)
            .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    private val accuracy: Flow<SensorAccuracy?> =
        guiding.flatMapLatest { on ->
            val source = rotation
            if (on && hasSensors && source != null) {
                source.readings.map<_, SensorAccuracy?> { it.accuracy }.distinctUntilChanged()
            } else {
                flowOf(null)
            }
        }.onStart { emit(null) }

    /** 手机顶边的指向（磁方位）：界面在每个显示帧上求值，在绘制阶段读。 */
    val pointer: StateFlow<Trajectory<Attitude?>> =
        attitudeFrames.map<SmoothedFrame<AttitudeSmoothed>?, Trajectory<Attitude?>> { f -> f?.state ?: Trajectory.constant(null) }
            .stateInScreen(viewModelScope, Trajectory.constant(null))

    // 指引文字每秒最多刷新 10 次，够读
    private val attitudeText: Flow<Attitude?> =
        attitudeFrames.map { f -> f?.let { it.state.at(it.nanos) } }
            .perFrame(maxHz = LIST_REFRESH_HZ)
            .onStart { emit(null) }

    private data class Inputs(
        val place: PlaceState,
        val elements: ElementSet,
        val forecast: Forecast,
        val selectedRise: Long?,
        val notice: ShownNotice?,
    )

    val state: StateFlow<SatPassUiState> =
        combine(
            combine(place, elements, forecast.onStart { emit(Forecast.None) }, selectedRise, notice, ::Inputs),
            clock,
            attitudeText,
            accuracy,
            declination,
        ) { i, now, attitude, acc, decl ->
            SatPassModel.build(i.place, i.elements, i.forecast, i.selectedRise, i.notice, now, attitude, acc, decl, hasSensors)
        }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, SatPassUiState(nowMillis = System.currentTimeMillis()))

    private companion object {
        const val TAG = "SatPass"
        const val RECOMPUTE_MILLIS = 10 * 60_000L
        const val NOTICE_MILLIS = 4_000L
        const val CHUNK_BYTES = 64 * 1024
    }
}
