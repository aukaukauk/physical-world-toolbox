package dev.toolbox.feature.colortemp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.CctValues
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.Smoother
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/**
 * 后置色温传感器的一条读数。
 *
 * @property kelvin 相关色温；传感器给的不是合理的色温时（没测出来时给的是几十万、几十亿）为 null。
 * @property dark 太暗，这时的色温来回乱跳，不显示。
 */
internal data class CctSample(val lux: Float, val kelvin: Float?, val dark: Boolean) {
    /** 能拿来显示的色温。 */
    val usableKelvin: Float? get() = kelvin.takeUnless { dark }
}

/**
 * 读后置色温传感器（`HardwareInventory.backCct`）的数组：第一个数是照度（lx），第二个是相关色温（K），
 * 后面是各颜色通道的原始值，不用。同一块传感器量的照度正好用来判断色温可不可信：带回差，低于 [DARK_ENTER_LUX] 算太暗，
 * 到 [DARK_EXIT_LUX] 以上才不算。两个值按实测定：8 lx 以下相邻两条读数常差上百 mired，10 lx 以上就稳了。
 *
 * 不是线程安全的，一路读数用一个。
 */
internal class CctSensorReader {
    private var dark = false

    /** 数组太短、照度不是正常的数时返回 null，这一条不要。 */
    fun read(values: FloatArray): CctSample? {
        if (values.size < 2) return null
        val lux = values[CctValues.LUX]
        if (!lux.isFinite() || lux < 0f) return null
        dark = lux < if (dark) DARK_EXIT_LUX else DARK_ENTER_LUX
        return CctSample(lux, values[CctValues.KELVIN].takeIf { it in CctValues.MIN_K..CctValues.MAX_K }, dark)
    }

    companion object {
        const val DARK_ENTER_LUX = CctValues.DARK_LUX
        const val DARK_EXIT_LUX = 10f
    }
}

/** 来了一条读数：后置色温传感器的（[back]），或者正面光线传感器的照度（[front]）。 */
internal class CctInput(val back: CctSample? = null, val front: Float? = null)

/** 页面上的三个数，还没有的是 null。 */
internal data class CctReading(val lux: Float?, val kelvin: Float?, val front: Float?)

/** 平滑后的三个数怎么走；[dark] 是太暗，这时 [kelvin] 不给。 */
internal class CctSmoothed(
    private val lux: OneEuroState?,
    private val kelvin: OneEuroState?,
    private val front: OneEuroState?,
    val dark: Boolean,
) : Trajectory<CctReading> {
    override fun at(nanos: Long) = CctReading(lux?.at(nanos), kelvin?.at(nanos), front?.at(nanos))

    override fun isSettled(nanos: Long): Boolean =
        lux?.isSettled(nanos) != false && kelvin?.isSettled(nanos) != false && front?.isSettled(nanos) != false
}

/**
 * 两颗传感器的三个数各过各的 One Euro。照度和色温都是从小到大跨度很大的量，按比例滤，用同一组参数。
 *
 * 放在一个平滑器里，是为了一起刷新：各用各的，三个数就有三个 60 Hz 的节拍，光稍微晃一点，一秒要醒将近两百次。
 */
internal class CctSmoother : Smoother<CctInput, CctSmoothed> {
    private val lux = OneEuroFilter(Smoothing.LUX)
    private val kelvin = OneEuroFilter(Smoothing.LUX)
    private val front = OneEuroFilter(Smoothing.LUX)
    private var dark = false
    private var usable = false

    override fun update(value: CctInput, nanos: Long): CctSmoothed {
        val back = value.back
        if (back != null) {
            lux.update(back.lux, nanos)
            back.usableKelvin?.let { kelvin.update(it, nanos) }
            dark = back.dark
            usable = back.usableKelvin != null
        }
        value.front?.takeIf { it.isFinite() }?.let { front.update(it, nanos) }
        return CctSmoothed(lux.state, kelvin.state.takeIf { usable }, front.state, dark)
    }
}

/**
 * 只要色温的页面用这个（照度计下面那张卡）：订阅着就读 [sensor]，照色温计同样的规矩平滑、判断太暗，
 * 看得出变化才发，每秒最多 60 次。照度不给。
 */
internal fun backCctState(sensor: SensorSource): Flow<ColorTempUiState> = combine(
    flow {
        val reader = CctSensorReader()
        emitAll(sensor.readings.mapNotNull { r -> reader.read(r.values)?.let { CctInput(back = it) } })
    }
        .smoothPerFrame({ CctSmoother() })
        .map<SmoothedFrame<CctSmoothed>, SmoothedFrame<CctSmoothed>?> { it }
        .onStart { emit(null) },
    sensor.status.map { (it as? SensorStatus.Unavailable)?.reason },
) { frame, trouble ->
    ColorTempUiState(
        kelvin = frame?.let { it.state.at(it.nanos).kelvin }?.toDouble(),
        method = CctMethod.SENSOR,
        hint = if (frame?.state?.dark == true) ColorTempHint.DARK else null,
        trouble = trouble,
    )
}.distinctUntilChanged(ColorTempUiState::looksLike)

/**
 * 用后置色温传感器的色温计：不开摄像头，不要权限。没有这颗传感器的手机走 [ColorTempViewModel]。
 *
 * @param sensor 后置色温传感器；本机没有时为 null（这时页面不用它）。
 * @param frontLight 正面的光线传感器，只用来显示正面的照度。
 */
class CctSensorViewModel(
    private val sensor: SensorSource?,
    private val frontLight: SensorSource?,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    val available: Boolean get() = sensor != null

    /** 传感器的键，「原始数据」打开它。 */
    val sourceKey get() = sensor?.key

    /** 录制：每条传感器读数一行，见 [CctSensorRecording]，离开页面、锁屏也接着录。 */
    override val recorder = Recorder(store = records, scope = viewModelScope, finishScope = appScope)

    private val trouble = MutableStateFlow<SensorUnavailable?>(null)

    init {
        if (sensor != null) viewModelScope.launch {
            sensor.status.collect { status ->
                val reason = (status as? SensorStatus.Unavailable)?.reason
                trouble.value = reason
                if (reason != null) recorder.stop(StopCause.SOURCE_LOST)
            }
        }
    }

    /** 每条读数都读一遍；在录时记的是没有平滑过的值。 */
    private fun measure(readings: Flow<SensorReading>): Flow<CctSample> {
        val reader = CctSensorReader()
        val row = DoubleArray(CctSensorRecording.COLUMNS.size)
        // 精度变化时系统会把同一条读数再发一次，不重复记
        var lastStamp = Long.MIN_VALUE
        return readings.mapNotNull { r ->
            val sample = reader.read(r.values) ?: return@mapNotNull null
            if (recorder.isRecording && r.timestampNanos != lastStamp) {
                lastStamp = r.timestampNanos
                CctSensorRecording.fill(row, sample)
                recorder.append(row)
            }
            sample
        }
    }

    /** 最后一条读数留着：切走一会儿再回来，先写着它，不空着等传感器重新打开。 */
    private val samples: Flow<CctSample>? = sensor?.let {
        measure(it.readings).shareIn(viewModelScope + SensorThread.dispatcher, SharingStarted.WhileSubscribed(), replay = 1)
    }

    /** 平滑、拼状态都在读数到达的那条线程上做，看得出变化了主线程才醒；每秒最多刷新 60 次。 */
    val state: StateFlow<ColorTempUiState> = if (samples == null) {
        MutableStateFlow(ColorTempUiState())
    } else {
        combine(
            merge(
                samples.map { CctInput(back = it) },
                (frontLight?.readings ?: emptyFlow()).map { CctInput(front = it.x) },
            )
                .smoothPerFrame({ CctSmoother() })
                // 一条读数都还没来时也要给页面一份，读不到数的原因才写得出来
                .map<SmoothedFrame<CctSmoothed>, SmoothedFrame<CctSmoothed>?> { it }
                .onStart { emit(null) },
            trouble,
        ) { frame, t ->
            val now = frame?.let { it.state.at(it.nanos) }
            ColorTempUiState(
                kelvin = now?.kelvin?.toDouble(),
                lux = now?.lux.takeIf { t == null },
                frontLux = now?.front,
                hasFrontLux = frontLight != null,
                method = CctMethod.SENSOR,
                hint = if (frame?.state?.dark == true) ColorTempHint.DARK else null,
                trouble = t,
            )
        }
            .distinctUntilChanged(ColorTempUiState::looksLike)
            .stateInScreenWhenChanged(viewModelScope, ColorTempUiState(method = CctMethod.SENSOR, hasFrontLux = frontLight != null))
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else if (sensor != null && trouble.value == null) {
            recorder.start(ToolId.COLOR_TEMPERATURE, toolName, CctSensorRecording.COLUMNS, sourceKey = sensor.key.encode())
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }
}

/** 用传感器时录什么：每条读数一行，都是传感器给的原值。太暗时的色温也照记，旁边那列照度看得出可不可信。 */
internal object CctSensorRecording {
    val COLUMNS = listOf(
        RecordColumn("cct", "相关色温（后置传感器原始读数，${CctSensorReader.DARK_ENTER_LUX.toInt()} lx 以下不可靠）", "K"),
        RecordColumn("lux", "照度（后置传感器原始读数）", "lx"),
    )

    /** 把一条读数填进 [row]（按 [COLUMNS] 的顺序）。没测出色温时那一格留空。 */
    fun fill(row: DoubleArray, sample: CctSample) {
        row[0] = sample.kelvin?.toDouble() ?: Double.NaN
        row[1] = sample.lux.toDouble()
    }
}
