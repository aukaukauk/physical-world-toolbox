package dev.toolbox.core.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.toolbox.core.catalog.ToolId

/**
 * 一个工具上次用的选项：单位、模式、波形、排序这类。ViewModel 建立时读，用户每次改时写。
 *
 * 不放运行状态、音量、归零、手输的文字，也不放筛选条件（下次打开会莫名少东西）。校准、步长这些测量要用的值
 * 各有各的存储，不受「记住上次选项」这个开关影响。
 *
 * 读出来的值可能是旧版本存的，或者现在的硬件已经用不了：用下面几个带默认值的函数读，认不出就用默认值。
 */
interface ToolOptions {
    /** 存着的原文；没存过、开关关着时为 null。 */
    fun read(key: String): String?

    fun write(key: String, value: String)

    /** 什么都不记：预览和不关心选项的测试用。 */
    object None : ToolOptions {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String) = Unit
    }
}

inline fun <reified E : Enum<E>> ToolOptions.choice(key: String, default: E): E {
    val name = read(key) ?: return default
    return enumValues<E>().firstOrNull { it.name == name } ?: default
}

/** 不在 [range] 里的当没存过。 */
fun ToolOptions.int(key: String, default: Int, range: IntRange): Int = read(key)?.toIntOrNull()?.takeIf { it in range } ?: default

/** 没存过、不是有限的数时为 null；范围由调用方夹。 */
fun ToolOptions.doubleOrNull(key: String): Double? = read(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }

fun ToolOptions.flag(key: String, default: Boolean): Boolean = read(key)?.toBooleanStrictOrNull() ?: default

fun ToolOptions.put(key: String, value: Enum<*>) = write(key, value.name)
fun ToolOptions.put(key: String, value: Int) = write(key, value.toString())
fun ToolOptions.put(key: String, value: Double) = write(key, value.toString())
fun ToolOptions.put(key: String, value: Boolean) = write(key, value.toString())

/** 选项的键。同一个工具里不重复就行，各工具之间互不相干。 */
object OptionKey {
    const val MODE = "mode"
    const val KIND = "kind"
    const val COUNT = "count"
    const val UNIT = "unit"
    const val VIEW = "view"
    const val SOURCE = "source"
    const val OUTPUT = "output"
    const val SORT = "sort"
    const val GROUPING = "grouping"
    const val DETAILS = "details"
    const val LEVEL = "level"
    const val HZ = "hz"
    const val SPEED = "speed"
    const val WAVEFORM = "waveform"
    const val SWEEP_MODE = "sweep_mode"
    const val SWEEP_SECONDS = "sweep_seconds"
    const val NOISE = "noise"
    const val AXIS = "axis"
    const val AVERAGING = "averaging"
    const val TIMEBASE = "timebase"
    const val REFERENCE = "reference"
    const val BPM = "bpm"
    const val METER = "meter"
    const val THRESHOLD = "threshold"
    const val SIDE = "side"
    const val TARGET = "target"
    const val TRUE_NORTH = "true_north"
    const val FORMAT = "format"
    const val STATION = "station"
    const val ALTERNATE_TONE = "alternate_tone"
    const val HEX_SIZE = "hex_size"
    const val PROTOCOL = "protocol"
    const val BASE = "base"
    const val BRAND = "brand"
    const val COMMAND = "command"
    const val INTERVAL_SECONDS = "interval_seconds"
    const val SHOT_COUNT = "shot_count"
    const val BAUD_RATE = "baud_rate"
    const val DATA_BITS = "data_bits"
    const val PARITY = "parity"
    const val STOP_BITS = "stop_bits"
    const val ENDING = "ending"
    const val DICE = "dice"
    const val MODIFIER = "modifier"
    const val PICK = "pick"
    const val SIM_KIND = "sim_kind"
    const val SIM_NAME = "sim_name"
    const val CAMERA = "camera"
    const val MICROPHONE = "microphone"
}

/** 全部工具的选项。[of] 取某个工具的那一份，[clear] 全部忘掉。 */
interface ToolOptionStore {
    fun of(tool: ToolId): ToolOptions

    fun clear()
}

/**
 * 存在 SharedPreferences 里，键是「工具.选项」。
 *
 * @param enabled 「记住上次选项」现在开没开。关着时不读也不写。
 */
class PreferencesToolOptionStore(context: Context, private val enabled: () -> Boolean) : ToolOptionStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("tool_options", Context.MODE_PRIVATE)

    override fun of(tool: ToolId): ToolOptions = object : ToolOptions {
        override fun read(key: String): String? = if (enabled()) prefs.getString("${tool.name}.$key", null) else null

        // apply()：内存里立刻生效，写盘在后台；拖动时连着写，中间的几次会合并
        override fun write(key: String, value: String) {
            if (enabled() && read(key) != value) prefs.edit { putString("${tool.name}.$key", value) }
        }
    }

    override fun clear() = prefs.edit { clear() }
}

/** 只放在内存里：单元测试用。 */
class MemoryToolOptions(private val values: MutableMap<String, String> = mutableMapOf()) : ToolOptions {
    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String) {
        values[key] = value
    }
}
