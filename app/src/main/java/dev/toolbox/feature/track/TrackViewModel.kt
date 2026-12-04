package dev.toolbox.feature.track

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreen
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 轨迹测量的界面状态（纯数据）。
 *
 * @property locating 页面已经打开卫星定位（有权限、定位开关开着）。
 * @property fixAccuracyMeters 最近一次定位的精度；还没定位或者已经超过 [TrackModel.FIX_STALE_MILLIS] 没有新结果为 null。
 * @property hasFix 最近有定位结果（精度可能为空）。
 * @property distanceMeters 走过的距离；还没有点为 null。
 * @property shape 轨迹的平面形状、是否闭合、面积。
 * @property export 导出 GPX 进行到哪一步、有没有出错。
 */
internal data class TrackUiState(
    val recordState: RecordState = RecordState.IDLE,
    val autoStopped: Boolean = false,
    val locating: Boolean = false,
    val hasFix: Boolean = false,
    val fixAccuracyMeters: Float? = null,
    val pointCount: Int = 0,
    val distanceMeters: Double? = null,
    val elapsedMillis: Long = 0,
    val closedManually: Boolean = false,
    val shape: TrackShape = TrackShape.of(emptyList(), false),
    val lastDecision: FixDecision? = null,
    val export: ExportStatus = ExportStatus.IDLE,
    val clearArmed: Boolean = false,
) {
    val recording: Boolean get() = recordState == RecordState.RECORDING
    val hasPoints: Boolean get() = pointCount > 0

    /** 有点、也没在写文件时才能导出（记录中也可以，导出当时已有的点）。 */
    val canExport: Boolean get() = hasPoints && export != ExportStatus.WRITING
}

/** 导出 GPX 的状态。 */
internal enum class ExportStatus {
    IDLE,

    /** 正在写文件，写完交给系统分享面板。 */
    WRITING,

    /** 写文件失败（存储满了、目录不可写）。 */
    WRITE_FAILED,

    /** 文件写好了，但没有能接收它的应用（或分享面板打不开）。 */
    SHARE_FAILED,
}

/** 记录状态和最近一次定位 → 界面状态（纯函数，有单元测试）。 */
internal object TrackModel {
    /** 这么久没有新的定位结果就当作没有信号。 */
    const val FIX_STALE_MILLIS = 5_000L

    fun uiState(
        session: TrackSession,
        fix: TrackPoint?,
        locating: Boolean,
        now: Long,
        export: ExportStatus = ExportStatus.IDLE,
        clearArmed: Boolean = false,
    ): TrackUiState {
        val fresh = fix != null && now - fix.timeMillis <= FIX_STALE_MILLIS
        return TrackUiState(
            recordState = session.state,
            autoStopped = session.autoStopped,
            locating = locating,
            hasFix = fresh,
            fixAccuracyMeters = if (fresh) fix.accuracyMeters else null,
            pointCount = session.points.size,
            distanceMeters = if (session.points.isEmpty()) null else session.distanceMeters,
            elapsedMillis = session.elapsedMillis(now),
            closedManually = session.closedManually,
            shape = TrackShape.of(session.points, session.closedManually),
            lastDecision = session.lastDecision,
            export = export,
            clearArmed = clearArmed,
        )
    }

    /** 定位结果 → 轨迹点。海拔只取海平面高（导出 GPX 用），系统只给了椭球高时为 null。 */
    fun point(fix: GnssLocation) = TrackPoint(
        position = GeoPoint(fix.latitude, fix.longitude),
        accuracyMeters = fix.accuracyMeters,
        timeMillis = fix.timestampNanos / 1_000_000,
        utcMillis = fix.timeMillis.takeIf { it > 0 },
        mslAltitudeMeters = fix.mslAltitudeMeters?.takeIf { it.isFinite() },
    )
}

/**
 * 轨迹测量。只在这一页开着、app 在前台时记录：卫星定位由数据源在退到后台时关掉，页面同时把记录停下
 * （[onBackground]），回来后由用户点「继续记录」。没有后台服务；轨迹不自动保存，离开这一页就丢了，
 * 要留下用「导出 GPX」（[export]）。
 *
 * 定位用 [LocationSource.gnssLocations]：除了位置和精度，还带着 UTC 时间和海平面高，导出 GPX 要用。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TrackViewModel(
    private val location: LocationSource,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val session = MutableStateFlow(TrackSession())
    private val exportStatus = MutableStateFlow(ExportStatus.IDLE)
    private val clearArmed = MutableStateFlow(false)
    private var exportJob: Job? = null
    private var exportNoticeJob: Job? = null
    private var clearJob: Job? = null

    private val exportFiles = Channel<File>(Channel.BUFFERED)

    /** 写好的 GPX 文件，页面收到后交给系统分享面板。 */
    val exports: Flow<File> = exportFiles.receiveAsFlow()

    /** 精确位置权限和定位开关都到位、页面也展开完了才打开卫星定位。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    fun toggleRecording() = session.update { if (it.recording) it.stop(clock()) else it.start(clock()) }

    /** 退到后台、锁屏：停下记录（卫星定位这时也关了），回来由用户决定继续。 */
    fun onBackground() = session.update { it.stop(clock(), auto = true) }

    fun undo() = session.update { it.undo() }

    fun toggleClosed() = session.update { it.toggleClosed() }

    /** 清空要点两次：第一次按钮变成「再点一次清空」，3 秒内再点才清。 */
    fun clear() {
        clearJob?.cancel()
        if (clearArmed.value) {
            clearArmed.value = false
            session.value = TrackSession()
        } else {
            clearArmed.value = true
            clearJob = viewModelScope.launch {
                delay(CLEAR_CONFIRM_MILLIS)
                clearArmed.value = false
            }
        }
    }

    /**
     * 导出 GPX：把此刻已有的点（记录中也可以）在 IO 线程上写进 [newFile] 给的文件，写好后从 [exports] 发出。
     * 没有点、或者上一次还没写完时什么也不做。写失败时状态是 [ExportStatus.WRITE_FAILED]，几秒后消失。
     *
     * @param newFile 按文件名拿到要写的位置（页面传 `Exports.newFile`）。
     * @param trackName 轨迹名，写进 GPX 的 `<name>`。
     * @param creator 应用名，写进 GPX 的 `creator`。
     */
    fun export(newFile: (String) -> File, trackName: String, creator: String) {
        if (exportJob?.isActive == true) return
        val s = session.value
        if (s.points.isEmpty()) return
        val now = wallClock()
        val shape = TrackShape.of(s.points, s.closedManually)
        val track = GpxTrack(
            name = trackName,
            description = TrackGpx.summary(s.distanceMeters, shape.areaSquareMeters, s.points.size),
            creator = creator,
            createdUtcMillis = now,
            points = s.points,
        )
        exportNoticeJob?.cancel()
        exportStatus.value = ExportStatus.WRITING
        exportJob = viewModelScope.launch {
            val file = try {
                withContext(io) {
                    newFile(exportFileName(FILE_TITLE, TrackGpx.EXTENSION, now)).also { f ->
                        f.bufferedWriter(Charsets.UTF_8).use { TrackGpx.write(it, track) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (file == null) {
                showExportProblem(ExportStatus.WRITE_FAILED)
            } else {
                exportStatus.value = ExportStatus.IDLE
                exportFiles.send(file)
            }
        }
    }

    /** 文件写好了，但页面打不开分享面板（没有能接收的应用）。 */
    fun onShareFailed() = showExportProblem(ExportStatus.SHARE_FAILED)

    private fun showExportProblem(status: ExportStatus) {
        exportNoticeJob?.cancel()
        exportStatus.value = status
        exportNoticeJob = viewModelScope.launch {
            delay(EXPORT_NOTICE_MILLIS)
            exportStatus.update { if (it == status) ExportStatus.IDLE else it }
        }
    }

    /** 最近一次定位。每个结果先交给记录状态处理（记录中才会记点）。 */
    private val fixes: Flow<TrackPoint?> = active.flatMapLatest { on ->
        if (on) {
            location.gnssLocations
                .map { TrackModel.point(it) }
                .onEach { p -> session.update { it.onFix(p) } }
                .map<TrackPoint, TrackPoint?> { it }
                .onStart { emit(null) }
        } else {
            flowOf(null)
        }
    }

    /** 每秒一次：用时和「多久没有新定位」靠它刷新。 */
    private val ticks: Flow<Long> = flow {
        while (true) {
            emit(clock())
            delay(TICK_MILLIS)
        }
    }

    private data class Extras(val locating: Boolean, val export: ExportStatus, val clearArmed: Boolean)

    val state: StateFlow<TrackUiState> =
        combine(
            session,
            fixes,
            ticks,
            combine(active, exportStatus, clearArmed, ::Extras),
        ) { s, fix, _, extras ->
            TrackModel.uiState(s, fix, extras.locating, clock(), extras.export, extras.clearArmed)
        }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, TrackUiState())

    companion object {
        /** 导出出错的提示显示多久。 */
        const val EXPORT_NOTICE_MILLIS = 5_000L

        /** 导出文件名的标题部分：「轨迹_20261203_2305.gpx」。 */
        const val FILE_TITLE = "轨迹"
        const val CLEAR_CONFIRM_MILLIS = 3_000L
        private const val TICK_MILLIS = 1_000L
    }
}
