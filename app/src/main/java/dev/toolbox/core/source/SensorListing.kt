package dev.toolbox.core.source

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorPermission
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey

/**
 * 系统传感器列表里的一项，去掉了 Android 类型，单元测试里可以直接构造。
 * 由 [HardwareProbe] 从 `SensorManager.getSensorList(Sensor.TYPE_ALL)` 逐个转换而来，顺序和系统列表一致。
 *
 * @property isDefault 是否就是 `getDefaultSensor(type)` 返回的那一个。
 */
data class RawSensor(
    val type: Int,
    val stringType: String,
    val name: String,
    val vendor: String,
    val isWakeUp: Boolean,
    val reportingMode: ReportingMode,
    val isDefault: Boolean,
    val info: SensorHardwareInfo,
)

/**
 * 「全部传感器」清单里的一项（去重之后）。纯数据。
 *
 * @property key 打开数据源页、订阅读数用的键。已知类型的默认实例是 [SourceKey.Builtin]，其余是 [SourceKey.Sensor]。
 * @property typeInfo 标准类型和认得的厂商私有类型的说明；其余的为 null，只显示 [stringType]、[name] 和原始数组。
 * @property isVendorPrivate 类型编号 ≥ `Sensor.TYPE_DEVICE_PRIVATE_BASE`。
 * @property hasWakeUpVariant 同一个传感器另有唤醒 / 非唤醒版本，已经合并到这一项里（见 [SensorListing]）。
 * @property info 代表实例的硬件信息。
 */
data class SensorEntry(
    val key: SourceKey,
    val type: Int,
    val stringType: String,
    val name: String,
    val vendor: String,
    val typeInfo: SensorTypeInfo?,
    val isVendorPrivate: Boolean,
    val reportingMode: ReportingMode,
    val isWakeUp: Boolean,
    val hasWakeUpVariant: Boolean,
    val isDefault: Boolean,
    val info: SensorHardwareInfo,
) {
    /** 厂商私有、含义也不知道的：归到「厂商私有」那一组，只看原始数组。 */
    val isUnexplained: Boolean get() = isVendorPrivate && typeInfo == null

    /** 对应的 [DataSourceId]（只有已知类型的默认实例才有）。 */
    val dataSource: DataSourceId? get() = key.builtinId

    /** 一次性触发的传感器（显著运动、各种手势）只列出，不持续订阅。 */
    val subscribable: Boolean get() = reportingMode != ReportingMode.ONE_SHOT

    /** 读数需要的权限；这一轮都不申请，订阅时报告「需要权限」。 */
    val requiredPermission: SensorPermission? get() = typeInfo?.permission

    /** 只在读数变化时上报（列表里的「变化时」）。 */
    val reportsOnChange: Boolean get() = reportingMode == ReportingMode.ON_CHANGE

    /** 系统声明的最快采样率（Hz），由最快间隔换算；「变化时」「一次性」等没有固定间隔的为 null。 */
    val nominalRateHz: Float? get() = info.nominalRateHz

    /** 圆点颜色用哪个分类；不认识的类型用设备本体的灰色。 */
    val category: Category get() = typeInfo?.category ?: Category.DEVICE

    /** 硬件信息「类型」一项、导出清单的「来历」。 */
    val kind: SensorKind
        get() = when {
            isVendorPrivate -> SensorKind.VENDOR
            typeInfo == null -> SensorKind.UNKNOWN
            typeInfo.composite -> SensorKind.COMPOSITE
            else -> SensorKind.HARDWARE
        }
}

/**
 * [SensorEntry] 里没有、导出清单时要写的几项硬件参数，用到时从系统传感器对象上读一次（[DataSources.extras]）。
 *
 * @property maxDelayMicros 最慢采样间隔（µs，`Sensor.getMaxDelay()`）；0 表示没有声明。
 * @property fifoReserved 硬件 FIFO 给这个传感器保留的事件数（`getFifoReservedEventCount()`）。
 * @property fifoMax FIFO 里这个传感器最多能存的事件数（`getFifoMaxEventCount()`）；0 表示没有批处理 FIFO。
 * @property dynamic 动态传感器（外接、运行时加入的，`isDynamicSensor()`）。
 */
data class SensorExtras(
    val maxDelayMicros: Int,
    val fifoReserved: Int,
    val fifoMax: Int,
    val dynamic: Boolean,
)

/**
 * 传感器的来历。按类型判断：AOSP 文档里列为融合（composite）的类型算 [COMPOSITE]，
 * 其余标准类型算 [HARDWARE]（个别机型可能用软件模拟，系统不提供判断办法）。
 */
enum class SensorKind(@StringRes val label: Int) {
    HARDWARE(R.string.sensor_kind_hardware),
    COMPOSITE(R.string.sensor_kind_composite),
    VENDOR(R.string.sensor_kind_vendor),
    UNKNOWN(R.string.sensor_kind_unknown),
}

/**
 * 系统传感器列表 → 去重后的清单。纯函数，单元测试覆盖。
 *
 * 去重与排序规则：
 * 1. **唤醒 / 非唤醒合并**：类型、厂商相同，名称去掉「wakeup / wake up / wake-up / non-wakeup」字样后相同，
 *    一个是唤醒型、一个不是 → 合并成一项，[SensorEntry.hasWakeUpVariant] 为 true。
 *    代表实例（订阅的那个）优先取 `getDefaultSensor` 返回的，其次非唤醒型，最后第一个。
 *    原因：两者数据一样；非唤醒型不会把系统从休眠里叫醒，而本 app 只在前台读，用不到唤醒。
 * 2. **同类型多个实例**：名称（去掉唤醒字样后）不同就是不同的传感器，各占一项。名称也完全相同的，
 *    按系统列表顺序配对（第 n 个唤醒型配第 n 个非唤醒型），各自独立成项，键里的 `ordinal` 区分。
 * 3. **键**：已知类型（[SensorTypeInfo.dataSource] 不为空）的默认实例用 [SourceKey.Builtin]，
 *    其余用代表实例的 [SourceKey.Sensor]。被合并掉的另一个版本也有自己的 [SourceKey.Sensor]（[instanceKeys]），
 *    但清单里不出现。
 * 4. **顺序**：先是首页数据源的那几种（按 [DataSourceId] 顺序），再是其余标准类型（按类型编号），
 *    再是不认识的标准编号，最后是厂商私有（按字符串类型、名称）。同一类型内保持系统列表顺序。
 */
object SensorListing {

    private val WAKE_MARK = Regex("""[\s_\-(\[]*(non[\s_\-]?)?wake[\s_\-]?up[\s_\-)\]]*""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s+""")

    /** 去掉名称里的唤醒字样，用来判断两个实例是不是同一个传感器的两个版本。 */
    fun baseName(name: String): String = name.replace(WAKE_MARK, " ").trim().replace(SPACES, " ")

    /**
     * 每个原始传感器自己的键（不合并），顺序和 [raw] 一致。
     * 类型、名称、厂商、唤醒型都相同的按出现顺序编号。
     */
    fun instanceKeys(raw: List<RawSensor>): List<SourceKey.Sensor> {
        val seen = HashMap<SourceKey.Sensor, Int>()
        return raw.map { s ->
            val base = SourceKey.Sensor(s.type, s.name, s.vendor, s.isWakeUp, 0)
            val n = seen.getOrDefault(base, 0)
            seen[base] = n + 1
            base.copy(ordinal = n)
        }
    }

    /** 去重后的清单。 */
    fun build(raw: List<RawSensor>): List<SensorEntry> {
        val keys = instanceKeys(raw)
        // 合并的分组键：类型、厂商、去掉唤醒字样的名称、同唤醒型里的第几个
        data class GroupKey(val type: Int, val vendor: String, val base: String, val nth: Int)

        val nthCounter = HashMap<Pair<GroupKey, Boolean>, Int>()
        val groups = LinkedHashMap<GroupKey, MutableList<Int>>()
        raw.forEachIndexed { i, s ->
            val g0 = GroupKey(s.type, s.vendor, baseName(s.name).lowercase(), 0)
            val counterKey = g0 to s.isWakeUp
            val nth = nthCounter.getOrDefault(counterKey, 0)
            nthCounter[counterKey] = nth + 1
            groups.getOrPut(g0.copy(nth = nth)) { mutableListOf() } += i
        }

        val entries = groups.values.map { members ->
            val rep = members.firstOrNull { raw[it].isDefault }
                ?: members.firstOrNull { !raw[it].isWakeUp }
                ?: members.first()
            val s = raw[rep]
            val typeInfo = SensorTypes.of(s.type, s.stringType)
            val builtin = typeInfo?.dataSource?.takeIf { s.isDefault }
            SensorEntry(
                key = builtin?.let { SourceKey.Builtin(it) } ?: keys[rep],
                type = s.type,
                stringType = s.stringType,
                name = s.name,
                vendor = s.vendor,
                typeInfo = typeInfo,
                isVendorPrivate = SensorTypes.isVendorType(s.type),
                reportingMode = s.reportingMode,
                isWakeUp = s.isWakeUp,
                hasWakeUpVariant = members.any { raw[it].isWakeUp } && members.any { !raw[it].isWakeUp },
                isDefault = s.isDefault,
                info = s.info,
            ) to rep
        }
        return entries
            .sortedWith(compareBy<Pair<SensorEntry, Int>>({ orderBucket(it.first) }, { orderWithinBucket(it.first) })
                .thenBy { it.second })
            .map { it.first }
    }

    private val HOME_ORDER: List<Int> = DataSourceId.entries.mapNotNull { SensorTypes.typeOf(it) }

    private fun orderBucket(e: SensorEntry): Int = when {
        e.type in HOME_ORDER -> 0
        e.isVendorPrivate -> 3
        e.typeInfo != null -> 1
        else -> 2
    }

    private fun orderWithinBucket(e: SensorEntry): String = when (orderBucket(e)) {
        0 -> HOME_ORDER.indexOf(e.type).toString().padStart(4, '0')
        1, 2 -> e.type.toString().padStart(10, '0')
        else -> e.stringType + "\u0000" + e.name
    }
}
