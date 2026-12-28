package dev.toolbox.feature.compass

import android.hardware.GeomagneticField
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.measure.map
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.flag
import dev.toolbox.core.settings.put
import dev.toolbox.core.shareInScreen
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.source.visibleMotion
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 方向从哪里来。 */
enum class HeadingSource { ROTATION_VECTOR, ACCEL_MAGNETOMETER, NONE }

/** 写在「磁偏角」卡片里的临时状态（真北没能启用的原因、正在定位）。 */
enum class CompassNotice { LOCATING, NO_LOCATION, PERMISSION_DENIED, PERMISSION_PERMANENTLY_DENIED, LOCATION_OFF }

/**
 * 指南针的文字状态，每秒最多刷新 60 次。表盘角度另走 [CompassViewModel.dialHeading] 的轨迹，按显示帧求值，只重画不重组。
 *
 * @property heading 显示的方向角（已按模式换算成磁北或真北），平滑后、整度带回差；没有读数或手机竖直（[upright]）时为 null。
 * @property trueNorthSelected 分段切换选中「真北」（含正在定位、还没换算的时候）。
 * @property declination 真北已生效时的磁偏角（东偏为正）；其余时候为 null。
 * @property skyViewSupported 本机支持卫星天空图（有卫星定位硬件）；不支持时「卫星天空图」按钮不可用。
 */
data class CompassUiState(
    val magnetometerPresent: Boolean = true,
    val headingSource: HeadingSource = HeadingSource.ROTATION_VECTOR,
    val heading: Float? = null,
    val fieldMicroTesla: Float? = null,
    val accuracy: SensorAccuracy? = null,
    val magRangeMicroTesla: Float? = null,
    val trueNorthSelected: Boolean = false,
    val declination: Float? = null,
    val notice: CompassNotice? = null,
    val held: Boolean = false,
    val skyViewSupported: Boolean = true,
    /** 显示「附近有磁干扰」：磁场强度出了正常范围，带回差（[CompassMath.interference]）。 */
    val interference: Boolean = false,
    /** 有读数，但手机竖着，算不出方向角。 */
    val upright: Boolean = false,
) {
    val available: Boolean get() = magnetometerPresent && headingSource != HeadingSource.NONE

    internal val center: DialCenter
        get() = when {
            heading != null -> DialCenter.HEADING
            upright -> DialCenter.UPRIGHT
            else -> DialCenter.EMPTY
        }

    /**
     * 决定版式的部分：方向角和磁场只留下有没有（有就写成 0），数字怎么跳都不算变。页面按它重组，数字由写它们的地方自己读。
     */
    internal val frame: CompassUiState
        get() = copy(heading = heading?.let { 0f }, fieldMicroTesla = fieldMicroTesla?.let { 0f })
}

/** 表盘中间写什么。[EMPTY]：还没有读数，空着。 */
internal enum class DialCenter { EMPTY, HEADING, UPRIGHT }

/**
 * @param skyViewSupported 本机是否支持卫星天空图，由页面按 [dev.toolbox.core.source.HardwareInventory] 给出。
 */
class CompassViewModel(
    private val sources: DataSources,
    skyViewSupported: Boolean = true,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val rotation = sources.sensor(DataSourceId.ROTATION_VECTOR)
    private val magnetometer = sources.sensor(DataSourceId.MAGNETIC_FIELD)
    private val accelerometer = sources.sensor(DataSourceId.ACCELEROMETER)

    private val headingSource = when {
        magnetometer == null -> HeadingSource.NONE
        rotation != null -> HeadingSource.ROTATION_VECTOR
        accelerometer != null -> HeadingSource.ACCEL_MAGNETOMETER
        else -> HeadingSource.NONE
    }

    private val baseState = CompassUiState(
        magnetometerPresent = magnetometer != null,
        headingSource = headingSource,
        magRangeMicroTesla = magnetometer?.info?.maximumRange?.takeIf { it > 0f },
        skyViewSupported = skyViewSupported,
    )

    private data class Controls(
        val trueNorthSelected: Boolean = false,
        /** 已算出的磁偏角；本次打开期间一直有效。 */
        val declination: Float? = null,
        val notice: CompassNotice? = null,
        val held: Held? = null,
    ) {
        /** 真北已生效：选中了真北，且有磁偏角。 */
        val appliedDeclination: Float? get() = if (trueNorthSelected) declination else null
    }

    /** 锁定那一刻的样子：文字、表盘，和当时的平滑结果（解锁后接着用，见 [smoothed]）。 */
    private class Held(val state: CompassUiState, val dial: Trajectory<Float?>, val sample: CompassSmoothed?)

    private val controls = MutableStateFlow(Controls())

    /** 几个传感器的读数按到达顺序合成一路，每条都进 [CompassSmoother]。 */
    private fun inputs(): Flow<CompassInput> {
        val field = magnetometer!!.readings.map { CompassInput.Field(it.values, it.accuracy) }
        return when (headingSource) {
            HeadingSource.ROTATION_VECTOR -> merge(
                rotation!!.readings.map { CompassInput.Heading(HeadingMath.fromRotationVector(it.values)) },
                field,
            )
            HeadingSource.ACCEL_MAGNETOMETER -> merge(accelerometer!!.readings.map { CompassInput.Gravity(it.values) }, field)
            HeadingSource.NONE -> emptyFlow()
        }
    }

    /**
     * 平滑后的读数。锁定期间文字和表盘都停着，用不到读数，传感器先关掉，解锁时再打开。
     * 重新打开以后磁场和方向谁先到不一定，还没到的接着写锁定时的（见 [CompassSmoother]），画面不闪空。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun smoothed(): Flow<SmoothedFrame<CompassSmoothed>> = flow {
        val fromVectors = headingSource == HeadingSource.ACCEL_MAGNETOMETER
        var before: CompassSmoothed? = null
        emitAll(
            controls.map { it.held }.distinctUntilChanged().flatMapLatest { held ->
                if (held != null) {
                    before = held.sample
                    emptyFlow()
                } else {
                    val last = before
                    inputs().smoothPerFrame({ CompassSmoother(fromVectors, last) })
                }
            },
        )
    }

    // 方向角（360° 周期）和磁场强度各过一个 One Euro（Smoothing.HEADING / MAGNETIC_FIELD）。每条读数都进滤波器
    // （在传感器线程上），之后每秒最多发 60 次；「变了才报」或读数停下来时也接着发，直到停稳，表盘和文字不会停在半路。
    private val samples = if (headingSource == HeadingSource.NONE || magnetometer == null) {
        emptyFlow()
    } else {
        smoothed()
    }.shareInScreen(viewModelScope)

    /** 文字最后一位的回差（方向角 1°、磁场 0.1 µT）。只在文字那一路（单个收集者）里用。 */
    private val steadyHeading = DisplayHysteresis(step = 1f, period = 360f)
    private val steadyField = DisplayHysteresis(step = 0.1f)

    /** 上一次是不是在提示磁干扰（带回差）。同样只在文字那一路里读写。 */
    private var interfering = false

    /**
     * 表盘角度的轨迹：平滑后的磁北方向角。真北要加的磁偏角由界面加（[CompassUiState.declination]），切换时好过渡。
     * 每秒最多换 60 次，界面在每个显示帧上求值、在绘制阶段读。放着不动时不再发（[visibleMotion]），界面也就不重画。
     */
    val dialHeading: StateFlow<Trajectory<Float?>> =
        combine(samples, controls) { s, c -> SmoothedFrame(c.held?.dial ?: s.state.map { v -> v.heading }, s.nanos) }
            .visibleMotion(CompassMath::pixelsBetween)
            .stateInScreenWhenChanged(viewModelScope, Trajectory.constant(null))

    /** 文字状态：和表盘同一份平滑结果，每秒最多刷新 60 次。 */
    val state: StateFlow<CompassUiState> =
        combine(
            samples.map<SmoothedFrame<CompassSmoothed>, SmoothedFrame<CompassSmoothed>?> { it }.onStart { emit(null) },
            controls,
        ) { s, c ->
            c.held?.state?.copy(trueNorthSelected = c.trueNorthSelected, notice = c.notice) ?: build(s, c)
        }.stateInScreenWhenChanged(viewModelScope, baseState)

    private var locateJob: Job? = null
    private var noticeJob: Job? = null

    fun toggleHold() {
        controls.update { c ->
            if (c.held != null) {
                c.copy(held = null)
            } else {
                val frozen = Trajectory.constant(dialHeading.value.at(System.nanoTime()))
                val sample = samples.replayCache.lastOrNull()?.let { it.state.frozenAt(it.nanos) }
                c.copy(held = Held(state.value.copy(held = true), frozen, sample))
            }
        }
    }

    /** 上次用的是真北，这次还没接着用。 */
    private var trueNorthPending = options.flag(OptionKey.TRUE_NORTH, false)

    /** 定位权限在手时由页面调：上次用真北的接着用真北。没有权限就留在磁北，不为它弹申请。 */
    fun restoreNorth() {
        if (trueNorthPending) useTrueNorth()
    }

    fun useMagneticNorth() {
        trueNorthPending = false
        options.put(OptionKey.TRUE_NORTH, false)
        locateJob?.cancel()
        controls.update { it.copy(trueNorthSelected = false, notice = null, held = null) }
    }

    /** 权限已到位：切到真北。第一次需要先拿一次大致位置算磁偏角。 */
    fun useTrueNorth() {
        trueNorthPending = false
        options.put(OptionKey.TRUE_NORTH, true)
        val c = controls.value
        if (c.declination != null) {
            controls.update { it.copy(trueNorthSelected = true, notice = null, held = null) }
            return
        }
        if (locateJob?.isActive == true) return
        controls.update { it.copy(trueNorthSelected = true, notice = CompassNotice.LOCATING, held = null) }
        locateJob = viewModelScope.launch {
            // 退到后台时数据源立即注销这次请求，回到前台后重新定位（提示仍是「正在获取大致位置」）
            val fix = sources.location.currentApproximate()
            if (fix == null) {
                controls.update { it.copy(trueNorthSelected = false) }
                showNotice(CompassNotice.NO_LOCATION)
                return@launch
            }
            val time = fix.timeMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
            val declination = GeomagneticField(
                fix.latitude.toFloat(),
                fix.longitude.toFloat(),
                (fix.altitudeMeters ?: 0.0).toFloat(),
                time,
            ).declination
            Log.i(TAG, "declination=$declination at ${fix.provider}")
            controls.update { it.copy(declination = declination, notice = null) }
        }
    }

    /** 用户没给权限（或定位开关关着）：留在磁北，说一句为什么。 */
    fun onTrueNorthDeclined(permission: PermissionUiState) {
        val notice = when {
            permission.status == PermissionStatus.Granted && !permission.locationEnabled -> CompassNotice.LOCATION_OFF
            permission.status == PermissionStatus.PermanentlyDenied -> CompassNotice.PERMISSION_PERMANENTLY_DENIED
            else -> CompassNotice.PERMISSION_DENIED
        }
        controls.update { it.copy(trueNorthSelected = false) }
        showNotice(notice)
    }

    private fun showNotice(notice: CompassNotice) {
        noticeJob?.cancel()
        controls.update { it.copy(notice = notice) }
        noticeJob = viewModelScope.launch {
            delay(NOTICE_MILLIS)
            controls.update { if (it.notice == notice) it.copy(notice = null) else it }
        }
    }

    /** 磁北方向角换成显示的方向角：真北已生效时加上磁偏角。 */
    private fun toShown(magneticHeading: Float, c: Controls): Float =
        c.appliedDeclination?.let { CompassMath.trueHeading(magneticHeading, it) } ?: magneticHeading

    private fun build(s: SmoothedFrame<CompassSmoothed>?, c: Controls): CompassUiState {
        val values = s?.let { it.state.at(it.nanos) }
        val heading = values?.heading?.let { steadyHeading.apply(toShown(it, c)) }
        val field = values?.fieldMicroTesla?.let(steadyField::apply)
        interfering = CompassMath.interference(field, interfering)
        return baseState.copy(
            heading = heading,
            fieldMicroTesla = field,
            interference = interfering,
            accuracy = s?.state?.accuracy,
            upright = s?.state?.upright == true,
            trueNorthSelected = c.trueNorthSelected,
            declination = c.appliedDeclination,
            notice = c.notice,
        )
    }

    private companion object {
        const val TAG = "Compass"
        const val NOTICE_MILLIS = 6_000L
    }
}
