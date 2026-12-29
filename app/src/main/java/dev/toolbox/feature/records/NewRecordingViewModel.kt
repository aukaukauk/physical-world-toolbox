package dev.toolbox.feature.records

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.BackgroundPlan
import dev.toolbox.core.record.BackgroundRecorder
import dev.toolbox.core.record.BackgroundStart
import dev.toolbox.core.record.RecordedSource
import dev.toolbox.core.record.RowWindow
import dev.toolbox.core.record.SourceRow
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.feature.datasource.MicRecording
import dev.toolbox.feature.datasource.SensorLayouts
import dev.toolbox.feature.datasource.SensorRecording
import dev.toolbox.feature.datasource.radio.CellularDetailRecording
import dev.toolbox.feature.datasource.radio.WifiDetailRecording
import kotlin.math.log10
import kotlin.math.pow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

/** 多久记一次。 */
enum class RecordInterval(val millis: Long, @StringRes val label: Int) {
    ALL(0, R.string.records_every_reading),
    HALF_SECOND(500, R.string.records_every_500ms),
    SECOND(1_000, R.string.records_every_1s),
    TWO_SECONDS(2_000, R.string.records_every_2s),
    FIVE_SECONDS(5_000, R.string.records_every_5s),
    TEN_SECONDS(10_000, R.string.records_every_10s),
    THIRTY_SECONDS(30_000, R.string.records_every_30s),
    MINUTE(60_000, R.string.records_every_1min),
    FIVE_MINUTES(300_000, R.string.records_every_5min),
    TEN_MINUTES(600_000, R.string.records_every_10min),
}

/** 能在后台录的一个数据源。 */
data class RecordableSource(
    val key: SourceKey,
    @StringRes val title: Int,
    val icon: DataSourceId,
    val category: Category = icon.category,
)

/** 本机有哪些能录、选中的合起来是一张什么样的表。 */
object NewRecording {

    fun sources(hardware: HardwareInventory): List<RecordableSource> {
        fun builtin(vararg ids: DataSourceId) = ids.filter(hardware::has).map { RecordableSource(it.key, it.shortTitle, it) }
        val back = listOfNotNull(
            hardware.backLight?.let { RecordableSource(it.key, R.string.source_back_light, DataSourceId.LIGHT) },
            hardware.backCct?.let { RecordableSource(it.key, R.string.source_back_cct, DataSourceId.LIGHT) },
            hardware.tof?.let { RecordableSource(it.key, R.string.source_tof, DataSourceId.PROXIMITY, Category.LIGHT_COLOR) },
        )
        return builtin(DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE, DataSourceId.MAGNETIC_FIELD, DataSourceId.LIGHT) + back +
            builtin(DataSourceId.PRESSURE, DataSourceId.MICROPHONE, DataSourceId.CELLULAR, DataSourceId.WIFI)
    }

    /**
     * 传感器按多快注册（微秒）：隔一段才记一次时不用那么快，省电。比记的快五倍，记的就是刚到的读数，最慢一秒一次。
     * null 是数据源平时的快慢。
     */
    fun periodMicros(interval: RecordInterval): Int? =
        if (interval == RecordInterval.ALL) null else (interval.millis * 1_000 / 5).coerceAtMost(1_000_000).toInt()
}

/** 麦克风隔一段记一次：这段时间的声音都算进去，电平按能量平均，峰值取最大，中间响过的不会漏。 */
class MicWindow : RowWindow {
    private var energy = 0.0
    private var frames = 0
    private var peak = Double.NEGATIVE_INFINITY
    private var clipped = 0.0
    private var source = Double.NaN

    override fun add(values: DoubleArray) {
        frames++
        // 全零的一帧没有电平：能量是 0，也算进平均
        if (!values[0].isNaN()) energy += 10.0.pow(values[0] / 10)
        if (!values[1].isNaN()) peak = maxOf(peak, values[1])
        clipped = maxOf(clipped, values[3])
        source = values[4]
    }

    override fun take(out: DoubleArray, offset: Int) {
        if (frames == 0) return
        if (energy > 0) out[offset] = 10 * log10(energy / frames)
        if (peak.isFinite()) out[offset + 1] = peak
        out[offset + 2] = if (energy > 0) 0.0 else 1.0
        out[offset + 3] = clipped
        out[offset + 4] = source
        energy = 0.0
        frames = 0
        peak = Double.NEGATIVE_INFINITY
        clipped = 0.0
    }
}

/** 「新录制」：选数据源、多久记一次、录多久，交给 [BackgroundRecorder]。 */
class NewRecordingViewModel(private val sources: DataSources, private val background: BackgroundRecorder) : ViewModel() {

    val choices: List<RecordableSource> = NewRecording.sources(sources.hardware)

    /**
     * 开始录，等文件建好（或者建不了）才返回。选中的一个都录不了时也算没能开始。
     *
     * @param lengthSeconds 录多久自动停；null 不限。
     * @param text 取字符串资源（数据源名、分量含义、单位）。
     */
    suspend fun start(selected: Set<SourceKey>, interval: RecordInterval, lengthSeconds: Int?, text: (Int) -> String): BackgroundStart {
        val picked = choices.filter { it.key in selected }.mapNotNull { choice -> recorded(choice, interval, text)?.let { choice to it } }
        if (picked.isEmpty()) return BackgroundStart.FAILED
        val columns = picked.flatMapIndexed { i, (_, source) ->
            if (picked.size == 1) source.columns else source.columns.map { RecordChart.prefixed(i, it) }
        }
        return background.start(
            BackgroundPlan(
                name = picked.joinToString("、") { text(it.first.title) },
                sources = picked.map { it.second },
                columns = columns,
                intervalMillis = interval.millis,
                durationMillis = lengthSeconds?.let { it * 1_000L },
                usesMicrophone = DataSourceId.MICROPHONE.key in selected,
            ),
        )
    }

    private fun recorded(choice: RecordableSource, interval: RecordInterval, text: (Int) -> String): RecordedSource? =
        when (choice.key) {
            DataSourceId.MICROPHONE.key -> sources.microphone?.let { mic ->
                RecordedSource(
                    mic.key, MicRecording.COLUMNS,
                    mic.readings.map { frame ->
                        SourceRow(frame.timestampNanos, DoubleArray(MicRecording.COLUMNS.size).also { MicRecording.fill(frame.samples, frame.audioSource, it) })
                    },
                    steady = true,
                    window = MicWindow(),
                    lost = mic.status.mapNotNull {
                        when (it) {
                            is MicStatus.Failed -> true
                            is MicStatus.Running -> false
                            else -> null
                        }
                    },
                    reopen = mic::retry,
                )
            }
            DataSourceId.WIFI.key -> sources.wifi?.let { wifi ->
                RecordedSource(
                    wifi.key, WifiDetailRecording.COLUMNS,
                    wifi.readings.map { r -> SourceRow(r.timestampNanos, DoubleArray(WifiDetailRecording.COLUMNS.size).also { WifiDetailRecording.fill(r, it) }) },
                )
            }
            DataSourceId.CELLULAR.key -> sources.cellular?.let { cellular ->
                // 后面几列是小区身份，要精确位置权限，这里不申请、也不录
                val columns = CellularDetailRecording.COLUMNS.take(CellularDetailRecording.PCI)
                RecordedSource(
                    cellular.key, columns,
                    cellular.readings.map { r ->
                        val row = DoubleArray(CellularDetailRecording.COLUMNS.size).also { CellularDetailRecording.fill(r, null, it) }
                        SourceRow(r.timestampNanos, row.copyOf(columns.size))
                    },
                    onChange = true,
                )
            }
            else -> sources.sensor(choice.key)?.let { sensor(it, choice, interval, text) }
        }

    private fun sensor(source: SensorSource, choice: RecordableSource, interval: RecordInterval, text: (Int) -> String): RecordedSource? {
        val type = source.typeInfo ?: return null
        val layout = SensorLayouts.of(source.key, source.info.type, type, source.info.maximumRange)
        val spec = SensorRecording.spec(layout, type.axes.size)
        val readings = NewRecording.periodMicros(interval)?.let(source::readings) ?: source.readings
        return RecordedSource(
            source.key,
            SensorRecording.columns(spec, type, text(choice.title), text),
            readings.map { r -> SourceRow(r.timestampNanos, DoubleArray(spec.width).also { SensorRecording.fill(spec, r.values, r.accuracy, it) }) },
            onChange = source.info.reportingMode == ReportingMode.ON_CHANGE,
            // 厂商私有的不敢说：登记成一直报的，也有变了才报的
            steady = source.info.reportingMode == ReportingMode.CONTINUOUS && !SensorTypes.isVendorType(source.info.type),
            lost = source.status.mapNotNull {
                when (it) {
                    is SensorStatus.Unavailable -> true
                    SensorStatus.Listening -> false
                    SensorStatus.Idle -> null
                }
            },
            reopen = source::retry,
        )
    }
}
