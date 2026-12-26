package dev.toolbox.feature.satpass

import android.content.ContentResolver
import android.hardware.GeomagneticField
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.attitude.Attitude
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 空间站过境。根数打开页面时自动下载（满一天才重新下载，见 [SatPassModel.downloadDue]），也能从剪贴板或文件来，存在本地；
 * 位置用一次性的大致位置（页面拿到权限、展开完以后调用 [setActive] 才去取）。
 * 预报在换星、换位置时和每 10 分钟重算一次；界面每秒刷新。离升起不到 10 分钟到落下之间才订阅旋转向量给指引。
 *
 * @param rotation 旋转向量传感器；本机没有时为 null，只少掉指引。
 * @param hasCompass 本机有磁力计（旋转向量的方位靠它）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SatPassViewModel(
    private val location: LocationSource,
    private val store: TleStore,
    private val download: TleDownload,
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

    // 下面三个 Job 只在主线程上读写
    private var locateJob: Job? = null
    private var noticeJob: Job? = null
    private var fetchJob: Job? = null

    private val loadJob: Job = viewModelScope.launch {
        val stored = withContext(Dispatchers.IO) { store.load() }
        val parsed = stored?.let { s -> withContext(Dispatchers.Default) { TleParser.parse(s.text).elements } }.orEmpty()
        val due = SatPassModel.downloadDue(stored?.downloadedAt, System.currentTimeMillis())
        elements.value = ElementSet(
            loaded = true,
            all = parsed,
            selected = SatPassModel.selectionAfter(parsed, stored?.selected),
            downloadedAt = stored?.downloadedAt,
            // 和「读过了」一起说：手里没有根数时主读数区直接等着，不先闪一下「还没有」
            fetch = if (due) Fetch.Running else Fetch.Idle,
        )
        if (due) refresh(asked = false)
    }

    /** 用户点了「更新」「重试」。 */
    fun update() {
        if (elements.value.loaded) refresh(asked = true)
    }

    /** 下载一次。自动下载没成时不打扰，只在没有数据可用时写在主读数区；[asked]（用户点的）才给提示。 */
    private fun refresh(asked: Boolean) {
        if (fetchJob?.isActive == true) return
        elements.update { it.copy(fetch = Fetch.Running) }
        fetchJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { download.fetch() }
            when (result) {
                is DownloadResult.Ok -> {
                    val old = elements.value
                    val now = System.currentTimeMillis()
                    val all = SatPassModel.merge(old.all, result.elements, now)
                    put(ElementSet(loaded = true, all = all, selected = SatPassModel.selectionAfter(all, old.selected), downloadedAt = now))
                    if (asked) show(ImportNotice.Loaded(result.elements.size, dropped = 0, skipped = 0, problem = null, truncated = false))
                }
                is DownloadResult.Failed -> {
                    elements.update { it.copy(fetch = Fetch.Failed(result.reason)) }
                    if (asked) show(ImportNotice.DownloadFailed(result.reason))
                }
            }
        }
    }

    /** 换上一份根数，存盘。 */
    private fun put(set: ElementSet) {
        elements.value = set
        viewModelScope.launch(Dispatchers.IO) { store.save(SatPassModel.serialize(set.all), set.selected, set.downloadedAt) }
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

    /** 用户点了「粘贴」：[text] 是剪贴板里的文字，没有文字时为 null。 */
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

    /** 去掉自己导入的卫星，只留空间站。 */
    fun keepStations() {
        val old = elements.value
        val stations = SatPassModel.stationsOf(old.all)
        if (stations.isEmpty() || stations.size == old.all.size) return
        val selected = SatPassModel.selectionAfter(stations, old.selected)
        if (selected != old.current?.catalogNumber) selectedRise.value = null
        dismissNotice()
        put(old.copy(all = stations, selected = selected))
    }

    private suspend fun accept(result: TleParseResult, truncated: Boolean) {
        if (result.elements.isEmpty()) {
            show(ImportNotice.Failed(result.problem ?: TleProblem.NoneFound))
            return
        }
        // 要和存着的并在一起，等读完盘
        loadJob.join()
        val old = elements.value
        val all = SatPassModel.merge(old.all, result.elements, System.currentTimeMillis())
        // 原来选的那颗不在这一份里时，改选新导入的第一颗
        val wanted = SatPassModel.selectionAfter(result.elements, old.selected)
        // 手动导入成了，刚才没下载成的那句就不用再写着
        val fetch = if (old.fetch is Fetch.Failed) Fetch.Idle else old.fetch
        put(old.copy(all = all, selected = SatPassModel.selectionAfter(all, wanted), fetch = fetch))
        selectedRise.value = null
        show(ImportNotice.Loaded(result.elements.size, result.dropped, result.skipped, result.problem, truncated))
    }

    /** 打开更新卡片时清掉上一次留下的提示，免得像是刚刚又失败了。 */
    fun dismissNotice() {
        noticeJob?.cancel()
        notice.value = null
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
        return try {
            resolver.openInputStream(uri)?.use { it.readUpTo(SatPassModel.MAX_FILE_BYTES) }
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

    private data class ForecastKey(val tle: Tle, val latitude: Double, val longitude: Double) {
        /** 同一颗星、同一个地方，只是根数更新了。 */
        fun sameTarget(other: ForecastKey?): Boolean =
            other != null && tle.catalogNumber == other.tle.catalogNumber && latitude == other.latitude && longitude == other.longitude
    }

    /**
     * 换星、换位置时从头算（先报「正在计算」），之后每 10 分钟悄悄重算一次。
     * 只是下载到了更新的根数时不清空，算好以后直接换上，时刻一般只差几秒。
     */
    private val forecast: SharedFlow<Forecast> =
        combine(place, elements) { p, e ->
            val tle = e.current
            if (p is PlaceState.Located && tle != null) ForecastKey(tle, p.latitude, p.longitude) else null
        }
            .distinctUntilChanged()
            .runningFold<ForecastKey?, Pair<ForecastKey?, Boolean>?>(null) { last, key -> key to (key?.sameTarget(last?.first) == true) }
            .filterNotNull()
            .flatMapLatest { (key, updated) ->
                if (key == null) {
                    flowOf(Forecast.None)
                } else {
                    flow {
                        while (true) {
                            emit(SatPassModel.forecast(key.tle, key.latitude, key.longitude, System.currentTimeMillis()))
                            delay(RECOMPUTE_MILLIS)
                        }
                    }.onStart { if (!updated) emit(Forecast.Computing) }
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

    private val accuracy: Flow<SensorAccuracy?> =
        guiding.flatMapLatest { on ->
            val source = rotation
            if (on && hasSensors && source != null) {
                source.readings.map<_, SensorAccuracy?> { it.accuracy }.distinctUntilChanged()
            } else {
                flowOf(null)
            }
        }.onStart { emit(null) }

    // 指引文字每秒最多刷新 10 次，够读
    private val attitudeText: Flow<Attitude?> =
        guiding.flatMapLatest { on ->
            val source = rotation
            if (on && hasSensors && source != null) {
                source.readings.smoothPerFrame({ AttitudeSmoother() }).map<_, Attitude?> { it.state.at(it.nanos) }
            } else {
                flowOf(null)
            }
        }
            .flowOn(Dispatchers.Default)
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
    }
}
