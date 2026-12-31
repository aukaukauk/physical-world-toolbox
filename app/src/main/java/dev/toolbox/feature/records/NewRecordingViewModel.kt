package dev.toolbox.feature.records

import android.os.Build
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.record.BackgroundPlan
import dev.toolbox.core.record.BackgroundRecorder
import dev.toolbox.core.record.BackgroundStart
import dev.toolbox.core.record.PageRecordings
import dev.toolbox.core.record.RecordedSource
import dev.toolbox.core.record.RowWindow
import dev.toolbox.core.record.SourceRow
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.tr
import dev.toolbox.feature.datasource.MicRecording
import dev.toolbox.feature.datasource.SensorLayouts
import dev.toolbox.feature.datasource.SensorRecording
import java.util.Locale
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

/**
 * 「新录制」里能选的一项：一个工具，或者一个传感器的原始读数。
 *
 * @property id 选中了哪几项按它记，工具和数据源不会重。
 * @property tool 录这个工具页面上的那些量；录原始读数的为 null，看 [source]。
 */
data class RecordChoice(
    val id: String,
    @StringRes val title: Int,
    val tool: ToolId? = null,
    val source: SourceKey? = null,
    val permission: AppPermission? = null,
) {
    companion object {
        fun of(tool: ToolId) = RecordChoice("tool:${tool.name}", ToolCatalog[tool].name, tool = tool, permission = RecordableTools.permission(tool))

        fun of(source: SourceKey, @StringRes title: Int) = RecordChoice(
            source.encode(), title, source = source, permission = AppPermission.MICROPHONE.takeIf { source == DataSourceId.MICROPHONE.key },
        )
    }
}

/** 页面上的一类：一个分类里能录的工具；[category] 为 null 的是传感器。 */
data class RecordGroup(val category: Category?, val choices: List<RecordChoice>)

/** 本机有哪些能录、选中的合起来是一张什么样的表。 */
object NewRecording {

    fun groups(hardware: HardwareInventory): List<RecordGroup> {
        val tools = RecordableTools.on(hardware).groupBy { ToolCatalog[it].category }
        return Category.entries.mapNotNull { c -> tools[c]?.let { RecordGroup(c, it.map(RecordChoice::of)) } } +
            listOfNotNull(RecordGroup(null, sensors(hardware)).takeIf { it.choices.isNotEmpty() })
    }

    // 激光测距传感器给的是一串没有公开含义的数，能看懂的距离在「激光测距」那个工具里
    private fun sensors(hardware: HardwareInventory): List<RecordChoice> {
        fun builtin(vararg ids: DataSourceId) = ids.filter(hardware::has).map { RecordChoice.of(it.key, it.shortTitle) }
        return builtin(DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE, DataSourceId.MAGNETIC_FIELD, DataSourceId.PRESSURE, DataSourceId.LIGHT) +
            listOfNotNull(
                hardware.backLight?.let { RecordChoice.of(it.key, R.string.source_back_light) },
                hardware.backCct?.let { RecordChoice.of(it.key, R.string.source_back_cct) },
            ) + builtin(DataSourceId.MICROPHONE)
    }

    /** 记录的名称。最多写 [NAMES_SHOWN] 个，再多就写前三个和一共几项（[many]，`%1$s` 是名字，`%2$d` 是项数）。 */
    fun name(names: List<String>, many: String): String =
        if (names.size <= NAMES_SHOWN) names.joinToString(tr("、", ", ")) else String.format(Locale.ROOT, many, names.take(NAMES_SHOWN - 1).joinToString(tr("、", ", ")), names.size)

    private const val NAMES_SHOWN = 4

    /**
     * 传感器按多快注册（微秒）：隔一段才记一次时不用那么快，省电。比记的快五倍，记的就是刚到的读数，最慢一秒一次。
     * null 是数据源平时的快慢。
     */
    fun periodMicros(interval: RecordInterval): Int? =
        if (interval == RecordInterval.ALL) null else (interval.millis * 1_000 / 5).coerceAtMost(1_000_000).toInt()

    /** 要自己去读、去算的（电池、振动）隔多久一次（毫秒）：平时 [usual]，记得稀时也是比记的快五倍，最慢十秒一次。 */
    fun pollMillis(interval: RecordInterval, usual: Long): Long = (interval.millis / 5).coerceIn(usual, SLOWEST_POLL_MILLIS)

    private const val SLOWEST_POLL_MILLIS = 10_000L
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

/** 「新录制」：选工具和传感器、多久记一次、录多久，交给 [BackgroundRecorder]。 */
class NewRecordingViewModel(
    private val sources: DataSources,
    private val background: BackgroundRecorder,
    private val tools: ToolRecordings,
) : ViewModel() {

    val groups: List<RecordGroup> = NewRecording.groups(sources.hardware)

    /**
     * 开始录，等文件建好（或者建不了）才返回。选中的一个都录不了时也算没能开始。
     *
     * @param selected 选中的 [RecordChoice.id]。
     * @param lengthSeconds 录多久自动停；null 不限。
     * @param text 取字符串资源（工具和数据源的名字、分量含义、单位）。
     */
    suspend fun start(selected: Set<String>, interval: RecordInterval, lengthSeconds: Int?, text: (Int) -> String): BackgroundStart {
        val picked = groups.flatMap { it.choices }.filter { it.id in selected }.mapNotNull { choice ->
            val recorded = if (choice.tool != null) tools.of(choice.tool, interval) else choice.source?.let { source(it, text(choice.title), interval, text) }
            recorded?.let { choice to it }
        }
        if (picked.isEmpty()) return BackgroundStart.FAILED
        val columns = picked.flatMapIndexed { i, (_, source) ->
            if (picked.size == 1) source.columns else source.columns.map { RecordChart.prefixed(i, it) }
        }
        val recorded = picked.map { it.second }
        val keys = recorded.flatMapTo(HashSet()) { it.others + it.key }
        return background.start(
            BackgroundPlan(
                name = NewRecording.name(picked.map { text(it.first.title) }, text(R.string.records_many)),
                sources = recorded,
                columns = columns,
                intervalMillis = interval.millis,
                durationMillis = lengthSeconds?.let { it * 1_000L },
                usesMicrophone = DataSourceId.MICROPHONE.key in keys,
                usesLocation = PageRecordings.usesLocation(keys, Build.VERSION.SDK_INT),
            ),
        )
    }

    private fun source(key: SourceKey, name: String, interval: RecordInterval, text: (Int) -> String): RecordedSource? =
        if (key == DataSourceId.MICROPHONE.key) {
            sources.microphone?.let { mic ->
                RecordedSource(
                    mic.key, MicRecording.COLUMNS,
                    mic.readings.map { frame ->
                        SourceRow(frame.timestampNanos, DoubleArray(MicRecording.COLUMNS.size).also { MicRecording.fill(frame.samples, frame.audioSource, it) })
                    },
                    steady = true,
                    window = MicWindow(),
                    lost = mic.lost,
                    reopen = mic::retry,
                )
            }
        } else {
            sources.sensor(key)?.let { sensor(it, name, interval, text) }
        }

    private fun sensor(source: SensorSource, name: String, interval: RecordInterval, text: (Int) -> String): RecordedSource? {
        val type = source.typeInfo ?: return null
        val layout = SensorLayouts.of(source.key, source.info.type, type, source.info.maximumRange)
        val spec = SensorRecording.spec(layout, type.axes.size)
        return RecordedSource(
            source.key,
            SensorRecording.columns(spec, type, name, text),
            source.at(interval).map { r -> SourceRow(r.timestampNanos, DoubleArray(spec.width).also { SensorRecording.fill(spec, r.values, r.accuracy, it) }) },
            onChange = source.reportsOnChange,
            steady = source.reportsSteadily,
            lost = source.lost,
            reopen = source::retry,
        )
    }
}
