package dev.toolbox.feature.compass

import android.hardware.GeomagneticField
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.LowPass
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 方向从哪里来。 */
enum class HeadingSource { ROTATION_VECTOR, ACCEL_MAGNETOMETER, NONE }

/** 页面上一句临时说明（真北没能启用的原因、正在定位）。 */
enum class CompassNotice { LOCATING, NO_LOCATION, PERMISSION_DENIED, PERMISSION_PERMANENTLY_DENIED, LOCATION_OFF }

/**
 * 指南针的文字状态，每帧刷新一次。表盘角度另走 [CompassViewModel.dialHeading]，也是每帧一次，只重画不重组。
 *
 * @property heading 显示的方向角（已按模式换算成磁北或真北），低通后；没有读数或手机竖直时为 null。
 * @property trueNorthSelected 分段切换选中「真北」（含正在定位、还没换算的时候）。
 * @property declination 真北已生效时的磁偏角（东偏为正）；只有这时才显示「磁偏角」一格。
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
) {
    val available: Boolean get() = magnetometerPresent && headingSource != HeadingSource.NONE
    val interference: Boolean get() = fieldMicroTesla?.let(CompassMath::isInterference) == true
    val needsCalibration: Boolean
        get() = accuracy == SensorAccuracy.LOW || accuracy == SensorAccuracy.UNRELIABLE ||
            accuracy == SensorAccuracy.NO_CONTACT
}

/**
 * @param skyViewSupported 本机是否支持卫星天空图，由页面按 [dev.toolbox.core.source.HardwareInventory] 给出。
 */
class CompassViewModel(
    private val sources: DataSources,
    skyViewSupported: Boolean = true,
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

    /** 一条合并后的读数：磁北方向角、磁场强度、精度。 */
    private class Sample(val heading: Float?, val field: Float, val accuracy: SensorAccuracy)

    private data class Controls(
        val trueNorthSelected: Boolean = false,
        /** 已算出的磁偏角；本次打开期间一直有效。 */
        val declination: Float? = null,
        val notice: CompassNotice? = null,
        val heldState: CompassUiState? = null,
        val heldDial: Float? = null,
    ) {
        /** 真北已生效：选中了真北，且有磁偏角。 */
        val appliedDeclination: Float? get() = if (trueNorthSelected) declination else null
    }

    private val controls = MutableStateFlow(Controls())

    // 退路算法：加速度计含手的晃动，磁力计有噪声，各给一个短低通（τ 100 ms）
    private val accelFilter = LowPass(0.1f)
    private val magFilter = LowPass(0.1f)

    /**
     * 磁北方向角，每帧最多一个。旋转向量先按帧合并再算方向角；退路算法的低通要吃每一条读数，
     * 滤完再按帧合并，方向角每帧最多算两次（两个传感器各来一次）。
     */
    private fun headingFlow(): Flow<Float?> = when (headingSource) {
        HeadingSource.ROTATION_VECTOR -> rotation!!.readings.perFrame().map { HeadingMath.fromRotationVector(it.values) }
        HeadingSource.ACCEL_MAGNETOMETER -> combine(
            accelerometer!!.readings.map { accelFilter.update(it.values.copyOf(3), it.timestampNanos) }.perFrame(),
            magnetometer!!.readings.map { magFilter.update(it.values.copyOf(3), it.timestampNanos) }.perFrame(),
        ) { a, m -> HeadingMath.fromAccelerometerAndMagnetometer(a, m) }
        HeadingSource.NONE -> emptyFlow()
    }

    private val samples = if (headingSource == HeadingSource.NONE || magnetometer == null) {
        emptyFlow()
    } else {
        combine(headingFlow(), magnetometer.readings.perFrame()) { h, m -> h to m }
            // 文字不另做低通：低通只在新读数到来时前进，传感器「变了才报」时会停在半路，和表盘对不上。
            .map { (h, m) -> Sample(h, SensorMath.magnitude(m.values), m.accuracy) }
            // 读数和低通都在 Default 上；shareIn 在 viewModelScope（主线程）里收集，主线程只收到按帧合并后的
            .flowOn(Dispatchers.Default)
    }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 表盘角度（显示的方向角，未平滑），每帧更新；界面在绘制阶段读。 */
    val dialHeading: StateFlow<Float?> =
        combine(samples, controls) { s, c ->
            c.heldDial ?: s.heading?.let { h -> c.appliedDeclination?.let { CompassMath.trueHeading(h, it) } ?: h }
        }.stateInScreen(viewModelScope, null)

    /** 文字状态，和表盘一样每帧更新。 */
    val state: StateFlow<CompassUiState> =
        combine(
            samples.map<Sample, Sample?> { it }.onStart { emit(null) },
            controls,
        ) { s, c ->
            c.heldState?.copy(trueNorthSelected = c.trueNorthSelected, notice = c.notice) ?: build(s, c)
        }.stateInScreen(viewModelScope, baseState)

    private var locateJob: Job? = null
    private var noticeJob: Job? = null

    fun toggleHold() {
        controls.update { c ->
            if (c.heldState != null) {
                c.copy(heldState = null, heldDial = null)
            } else {
                c.copy(heldState = state.value.copy(held = true), heldDial = dialHeading.value)
            }
        }
    }

    fun useMagneticNorth() {
        locateJob?.cancel()
        controls.update { it.copy(trueNorthSelected = false, notice = null, heldState = null, heldDial = null) }
    }

    /** 权限已到位：切到真北。第一次需要先拿一次大致位置算磁偏角。 */
    fun useTrueNorth() {
        val c = controls.value
        if (c.declination != null) {
            controls.update { it.copy(trueNorthSelected = true, notice = null, heldState = null, heldDial = null) }
            return
        }
        if (locateJob?.isActive == true) return
        controls.update { it.copy(trueNorthSelected = true, notice = CompassNotice.LOCATING, heldState = null, heldDial = null) }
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

    private fun build(s: Sample?, c: Controls): CompassUiState {
        val declination = c.appliedDeclination
        val heading = s?.heading?.let { h -> declination?.let { CompassMath.trueHeading(h, it) } ?: h }
        return baseState.copy(
            heading = heading,
            fieldMicroTesla = s?.field,
            accuracy = s?.accuracy,
            trueNorthSelected = c.trueNorthSelected,
            declination = declination,
            notice = c.notice,
        )
    }

    private companion object {
        const val TAG = "Compass"
        const val NOTICE_MILLIS = 6_000L
    }
}
