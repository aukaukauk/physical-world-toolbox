package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.SensorPermission
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorKind
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable

/** 页面标题：枚举里的数据源和标准类型用中文名，厂商私有和不认识的类型用系统给的名称。 */
sealed interface DetailTitle {
    data class Res(@StringRes val id: Int) : DetailTitle
    data class Raw(val text: String) : DetailTitle
}

/** 标题：枚举里的数据源用它的中文名；其余标准类型用类型的中文名；厂商私有和不认识的用系统名称。 */
internal fun titleOf(key: SourceKey, typeInfo: SensorTypeInfo?): DetailTitle = when (key) {
    is SourceKey.Builtin -> DetailTitle.Res(key.id.title)
    is SourceKey.Sensor -> typeInfo?.let { DetailTitle.Res(it.title) } ?: DetailTitle.Raw(key.name)
}

/** 读不到读数的原因。页面照样显示名称和硬件信息，主读数区换成原因，不画曲线、不放底部按钮。 */
sealed interface Blocker {
    /** 本机没有（导航参数来自别的设备、旧版本，或者传感器被系统去掉了）。 */
    data object Absent : Blocker

    /** 一次性触发的传感器：只列出，不订阅。 */
    data object TriggerOnly : Blocker

    /**
     * 需要权限才能读。[permission] 是权限名（「身体活动」）；不知道是哪个时为 null。
     * [requested] 为 true 时本应用会申请它（页面上有权限提示），false 时这一版不申请（心率这类）。
     */
    data class NeedsPermission(@StringRes val permission: Int?, val requested: Boolean = false) : Blocker

    /** 系统拒绝注册。 */
    data object RegisterFailed : Blocker
}

/**
 * 读不到读数的原因。
 *
 * - 本机没有 → [Blocker.Absent]。
 * - 数据源报告了原因（订阅以后才知道权限够不够、系统让不让注册）→ 照它说。
 * - 已经注册上 → 没有原因。
 * - 还没订阅上（刚进页面、在后台）→ 按清单预判：一次性触发的、需要权限的先显示原因，免得先闪一下空读数区。
 *   权限其实已经授予的话，订阅上以后状态变成「已注册」，原因随即消失。
 */
fun blockerOf(
    present: Boolean,
    status: SensorStatus?,
    reportingMode: ReportingMode?,
    permission: SensorPermission?,
): Blocker? = when {
    !present -> Blocker.Absent
    status is SensorStatus.Unavailable -> when (status.reason) {
        SensorUnavailable.TRIGGER_ONLY -> Blocker.TriggerOnly
        SensorUnavailable.NEEDS_PERMISSION -> Blocker.NeedsPermission(permission?.label, requestablePermission(permission) != null)
        SensorUnavailable.REGISTER_FAILED -> Blocker.RegisterFailed
    }
    status is SensorStatus.Listening -> null
    reportingMode == ReportingMode.ONE_SHOT -> Blocker.TriggerOnly
    permission != null -> Blocker.NeedsPermission(permission.label, requestablePermission(permission) != null)
    else -> null
}

/**
 * 传感器要的权限里，本应用会申请的那一个（和计步工具一样走权限闸门）：计步、步伐检测要「身体活动」。
 * 心率这类要的身体传感器权限这一版不申请，返回 null，页面照旧只列出、说明不申请。
 */
fun requestablePermission(permission: SensorPermission?): AppPermission? = when (permission) {
    SensorPermission.ACTIVITY_RECOGNITION -> AppPermission.ACTIVITY_RECOGNITION
    SensorPermission.BODY_SENSORS, null -> null
}

/** 界面要显示的一条读数（已经降频）。 */
data class LiveReading(
    val values: List<Float>,
    /** 最近一秒的实测采样率；「变化时才上报」的传感器读数不变时为 null。 */
    val sampleRateHz: Float?,
    val accuracy: SensorAccuracy,
)

fun SensorReading.toLive() = LiveReading(values.toList(), sampleRateHz, accuracy)

// ── 硬件信息 ──

/** 硬件信息格里的一项。 */
enum class InfoKind(@StringRes val label: Int) {
    NAME(R.string.datasource_info_name),
    VENDOR(R.string.datasource_info_vendor),
    KIND(R.string.datasource_info_kind),
    BASED_ON(R.string.datasource_info_based_on),
    RANGE(R.string.datasource_info_range),
    RESOLUTION(R.string.datasource_info_resolution),
    RATE(R.string.datasource_info_rate),
    POWER(R.string.datasource_info_power),
    REPORTING(R.string.datasource_info_reporting),
    ACCURACY(R.string.datasource_info_accuracy),
    CALIBRATION(R.string.datasource_info_calibration),
    TYPE_NUMBER(R.string.datasource_info_type_number),
    STRING_TYPE(R.string.datasource_info_string_type),
    ARRAY_LENGTH(R.string.datasource_info_array_length),
    SAMPLE_RATE(R.string.datasource_info_sample_rate),
    BIT_DEPTH(R.string.datasource_info_bit_depth),
    CHANNELS(R.string.datasource_info_channels),
    AUDIO_SOURCE(R.string.datasource_info_audio_source),
    FRAME(R.string.datasource_info_frame),
    CLIPPING(R.string.datasource_info_clipping),
}

/** 一项的值。界面把资源取成文字；数量的单位在后面空一格接上。 */
sealed interface InfoValue {
    data class Text(val text: String) : InfoValue
    data class Res(@StringRes val id: Int) : InfoValue

    /** 用「、」连起来的几个名字（融合传感器的来源）。 */
    data class ResList(val ids: List<Int>) : InfoValue

    /** 数字加单位；[style] 决定前面加不加「±」「0–」。 */
    data class Quantity(
        val number: String,
        @StringRes val unit: Int?,
        val style: RangeStyle = RangeStyle.PLAIN,
    ) : InfoValue

    /** 「960 个采样」这种带数字的资源。 */
    data class Count(@StringRes val format: Int, val count: Int) : InfoValue

    /** 还不知道（麦克风打开之前的音源），显示「—」。 */
    data object Missing : InfoValue
}

data class InfoField(val kind: InfoKind, val value: InfoValue)

/** 传感器来自哪里（硬件 / 融合 / 厂商私有 / 未知），和全传感器列表的标签一致。 */
fun sensorKindOf(type: Int, typeInfo: SensorTypeInfo?): SensorKind = when {
    SensorTypes.isVendorType(type) -> SensorKind.VENDOR
    typeInfo == null -> SensorKind.UNKNOWN
    typeInfo.composite -> SensorKind.COMPOSITE
    else -> SensorKind.HARDWARE
}

private fun Float.validPositive() = isFinite() && this > 0f

/**
 * 传感器页的硬件信息。系统给的无效值（空字符串、0、负数、非有限值）整项不出现。纯函数，单元测试覆盖。
 *
 * 顺序：型号、厂商、类型、来源、量程、分辨率、实际采样率、功耗、上报方式、精度；
 * 不是枚举里的数据源时再加类型编号、字符串类型、数组长度（看原始数组时要对照）。
 *
 * @param showIdentity 是否列出类型编号、字符串类型、数组长度。
 */
fun sensorInfoFields(
    info: SensorHardwareInfo,
    layout: SensorLayout,
    kind: SensorKind,
    basedOn: List<Int>,
    reading: LiveReading?,
    showIdentity: Boolean,
): List<InfoField> = buildList {
    info.name.trim().takeIf { it.isNotEmpty() }?.let { add(InfoField(InfoKind.NAME, InfoValue.Text(it))) }
    info.vendor.trim().takeIf { it.isNotEmpty() }?.let { add(InfoField(InfoKind.VENDOR, InfoValue.Text(it))) }
    add(InfoField(InfoKind.KIND, InfoValue.Res(kind.label)))
    if (basedOn.isNotEmpty()) add(InfoField(InfoKind.BASED_ON, InfoValue.ResList(basedOn)))
    if (info.maximumRange.validPositive()) {
        add(
            InfoField(
                InfoKind.RANGE,
                InfoValue.Quantity(DetailFormat.hardware(info.maximumRange), layout.unit, layout.rangeStyle),
            ),
        )
    }
    if (info.resolution.validPositive()) {
        add(InfoField(InfoKind.RESOLUTION, InfoValue.Quantity(DetailFormat.hardware(info.resolution), layout.unit)))
    }
    add(InfoField(InfoKind.RATE, rateValue(reading?.sampleRateHz, info.reportingMode)))
    if (info.powerMilliAmps.validPositive()) {
        add(InfoField(InfoKind.POWER, InfoValue.Quantity(DetailFormat.hardware(info.powerMilliAmps), R.string.unit_milliamp)))
    }
    add(InfoField(InfoKind.REPORTING, InfoValue.Res(info.reportingMode.label)))
    reading?.let {
        add(
            InfoField(
                if (layout.calibrationLabel) InfoKind.CALIBRATION else InfoKind.ACCURACY,
                InfoValue.Res(it.accuracy.label),
            ),
        )
    }
    if (showIdentity) {
        add(InfoField(InfoKind.TYPE_NUMBER, InfoValue.Text(info.type.toString())))
        info.stringType.trim().takeIf { it.isNotEmpty() }?.let { add(InfoField(InfoKind.STRING_TYPE, InfoValue.Text(it))) }
        reading?.let { add(InfoField(InfoKind.ARRAY_LENGTH, InfoValue.Text(it.values.size.toString()))) }
    }
}

/** 实际采样率：有实测值时写数值；「变化时」的传感器读数不变时写「变化时才上报」；其余是「—」。 */
fun rateValue(hz: Float?, mode: ReportingMode): InfoValue {
    val text = hz?.let { DetailFormat.rate(it) }
    return when {
        text != null -> InfoValue.Quantity(text, R.string.datasource_hz)
        mode == ReportingMode.ON_CHANGE -> InfoValue.Res(R.string.datasource_rate_on_change)
        else -> InfoValue.Missing
    }
}

/**
 * 键值格里哪些值太长、要占一整行（型号、厂商、字符串类型）。
 *
 * @param length 显示出来的值有多宽（[displayWidth]）。
 * @param wideAt 超过这么宽就占整行。
 */
fun isWideValue(length: Int, wideAt: Int = WIDE_VALUE_CHARS): Boolean = length > wideAt

/**
 * 键值格的顺序：占整行的长值（[isWideValue]）放在前面，其余保持原来的顺序跟在后面。
 * 返回各项的下标。排成几行由 `KeyValueGrid` 负责。纯函数，单元测试覆盖。
 *
 * @param lengths 每一项显示出来的值有多宽（[displayWidth]）。
 */
fun infoOrder(lengths: List<Int>, wideAt: Int = WIDE_VALUE_CHARS): List<Int> {
    val (wide, narrow) = lengths.indices.partition { isWideValue(lengths[it], wideAt) }
    return wide + narrow
}

/** 三列键值格里一格大约放得下十二个半角字符、六个汉字（14 sp，360 dp 宽）。 */
const val WIDE_VALUE_CHARS = 12

/**
 * 文字大约占几个半角字符宽：汉字、全角标点（「、」）和其他中日韩字符算 2，其余算 1。
 * 「加速度计、陀螺仪」只有 8 个字符，但在三分之一宽里放不下，要按 16 算。
 */
fun displayWidth(text: String): Int {
    var width = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        width += if (cp >= CJK_START) 2 else 1
        i += Character.charCount(cp)
    }
    return width
}

/** 从 CJK 部首补充开始，往后的中日韩文字、全角标点和全角字母都按两格宽算。 */
private const val CJK_START = 0x2E80

// ── 用到它的工具 ──

/** 工具药丸的状态。和分类页一致：本机缺硬件优先于「还没做」。 */
enum class ToolState { READY, TODO, UNSUPPORTED }

data class ToolChip(
    val id: ToolId,
    @StringRes val name: Int,
    val category: Category,
    val state: ToolState,
)

fun toolChips(tools: List<Tool>, supported: (Tool) -> Boolean): List<ToolChip> = tools.map {
    ToolChip(
        id = it.id,
        name = it.name,
        category = it.category,
        state = when {
            !supported(it) -> ToolState.UNSUPPORTED
            !it.implemented -> ToolState.TODO
            else -> ToolState.READY
        },
    )
}

// ── 原始数组的格子 ──

/**
 * 一个分量格。
 *
 * @property index 在 values 里的下标。
 * @property meaning 含义（类型表里有的话）。
 * @property bar 通道版式里格子下面的条：|v| / 数组里最大的 |v|，0..1；其余版式为 null。
 * @property line 非通道版式里这个分量在曲线上是第几条线（画线样）；不画时为 null。
 * @property selectable 能不能点来切换曲线（通道版式、且在 [SensorLayouts.MAX_CHANNELS] 之内）。
 */
data class ValueCell(
    val index: Int,
    @StringRes val meaning: Int?,
    val value: Float,
    val bar: Float?,
    val line: Int?,
    val selectable: Boolean,
    val selected: Boolean,
)

/** 默认只列出这么多格，其余点「展开全部」。 */
const val COLLAPSED_CELLS = 16

/**
 * 要逐格列出的分量。纯函数，单元测试覆盖。
 *
 * - 从 [SensorLayout.firstCell] 开始；数组变短时多的格子自然消失，选中的通道夹到最后一个。
 * - 超过 [COLLAPSED_CELLS] 个且没有展开时只给前 [COLLAPSED_CELLS] 个；选中的通道在后面时也带上它。
 */
fun valueCells(layout: SensorLayout, values: List<Float>, selected: Int, expanded: Boolean): List<ValueCell> {
    if (!layout.hasCells || values.size <= layout.firstCell) return emptyList()
    val channel = effectiveChannel(selected, values.size)
    val peak = if (layout.channelMode) values.maxOfOrNull { if (it.isFinite()) kotlin.math.abs(it) else 0f } ?: 0f else 0f
    val all = (layout.firstCell until values.size).map { i ->
        val v = values[i]
        val selectable = layout.channelMode && i < SensorLayouts.MAX_CHANNELS
        ValueCell(
            index = i,
            meaning = layout.cellMeanings.getOrNull(i),
            value = v,
            bar = if (layout.channelMode) {
                if (peak > 0f && v.isFinite()) (kotlin.math.abs(v) / peak).coerceIn(0f, 1f) else 0f
            } else {
                null
            },
            line = if (!layout.channelMode && layout.chart == ChartKind.AXES && i < layout.chartAxes) i else null,
            selectable = selectable,
            selected = selectable && i == channel,
        )
    }
    if (expanded || all.size <= COLLAPSED_CELLS) return all
    val head = all.take(COLLAPSED_CELLS)
    val sel = all.firstOrNull { it.selected }
    return if (sel != null && sel !in head) head + sel else head
}

/** 选中的通道夹到数组范围、也夹到曲线能保存的通道数之内。 */
fun effectiveChannel(selected: Int, size: Int): Int =
    selected.coerceIn(0, (minOf(size, SensorLayouts.MAX_CHANNELS) - 1).coerceAtLeast(0))

/** 曲线历史保存几个通道。 */
fun channelCount(size: Int): Int = size.coerceIn(1, SensorLayouts.MAX_CHANNELS)

// ── 页面状态 ──

/**
 * 底部按钮刚被点过、正显示「后续版本提供」的是哪一个。
 * 只剩蓝牙、GNSS 原始观测量两页还在用（它们的录制另行接入），接完后删掉。
 */
enum class LaterAction { RECORD, EXPORT }

/** 「后续版本提供」显示多久（同上，只剩蓝牙、GNSS 原始观测量两页在用）。 */
internal const val LATER_HINT_MILLIS = 2_000L

/** 页面上用户能改的东西：选中的通道、格子展没展开。 */
data class DetailFlags(
    val selectedChannel: Int = 0,
    val cellsExpanded: Boolean = false,
)

/**
 * 传感器数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有这个传感器。
 * @property info 系统报告的硬件信息；本机没有时为 null。
 * @property blocker 读不到读数的原因；能读时为 null。
 * @property waiting 已经注册、但好一会儿没有收到任何读数（「变化时」的传感器读数一直不变）。
 * @property reading 最近一条读数；还没有时为 null。离开页面再回来时保留上一次的，直到新读数到来。
 * @property panel 主读数区（大数字、三轴数值、参照刻度条）用的平滑后的分量（见 [smoothingFor]）；
 *   这种传感器不平滑、或者还没有读数时为 null，主读数区用原始读数。格子和曲线总是原始读数。
 * @property fields 硬件信息格。
 */
data class SensorDetailUiState(
    val title: DetailTitle,
    val layout: SensorLayout,
    val present: Boolean = true,
    val typeNumber: Int = 0,
    val blocker: Blocker? = null,
    val waiting: Boolean = false,
    val reading: LiveReading? = null,
    val panel: List<Float>? = null,
    val fields: List<InfoField> = emptyList(),
    val tools: List<ToolChip> = emptyList(),
    val flags: DetailFlags = DetailFlags(),
) {
    val readable: Boolean get() = blocker == null

    /** 主读数区显示的分量：平滑后的，不平滑时是原始读数。 */
    val panelValues: List<Float>? get() = panel ?: reading?.values

    val cells: List<ValueCell>
        get() = valueCells(layout, reading?.values.orEmpty(), flags.selectedChannel, flags.cellsExpanded)

    /** 可以逐格列出的分量一共几个（用来写「展开全部 N 个」）。 */
    val cellCount: Int
        get() = if (layout.hasCells) (reading?.values?.size?.minus(layout.firstCell) ?: 0).coerceAtLeast(0) else 0

    /** 曲线正在画的通道（通道版式）。 */
    val channel: Int get() = effectiveChannel(flags.selectedChannel, reading?.values?.size ?: 0)
}

/** 一个传感器页面不随读数变化的部分，ViewModel 构造时定下来。 */
data class SensorStatic(
    val title: DetailTitle,
    val layout: SensorLayout,
    val info: SensorHardwareInfo?,
    val type: Int,
    val kind: SensorKind,
    val basedOn: List<Int>,
    val permission: SensorPermission?,
    val tools: List<ToolChip>,
    val showIdentity: Boolean,
)

/**
 * 合成页面状态。纯函数，单元测试覆盖。
 *
 * @param panel 主读数区平滑后的分量；不平滑时为 null。读不到数（有 [Blocker]）时和读数一起丢掉。
 */
fun SensorStatic.reduce(
    status: SensorStatus?,
    reading: SensorReading?,
    waitedLong: Boolean,
    flags: DetailFlags,
    panel: List<Float>? = null,
): SensorDetailUiState {
    val present = info != null
    val blocker = blockerOf(present, status, info?.reportingMode, permission)
    val live = reading?.takeIf { blocker == null }?.toLive()
    return SensorDetailUiState(
        title = title,
        layout = layout,
        present = present,
        typeNumber = type,
        blocker = blocker,
        waiting = blocker == null && waitedLong && status is SensorStatus.Listening,
        reading = live,
        panel = panel?.takeIf { live != null },
        fields = info?.let { sensorInfoFields(it, layout, kind, basedOn, live, showIdentity) }.orEmpty(),
        tools = tools,
        flags = flags,
    )
}
