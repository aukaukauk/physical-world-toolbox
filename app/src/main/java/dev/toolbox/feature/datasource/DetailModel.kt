package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.CctValues
import dev.toolbox.core.catalog.SensorPermission
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorKind
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.ui.SourceGauge

/** 页面标题：枚举里的数据源和标准类型用中文名，厂商私有和不认识的类型用系统给的名称。 */
sealed interface DetailTitle {
    data class Res(@StringRes val id: Int) : DetailTitle
    data class Raw(val text: String) : DetailTitle
}

/** 标题：枚举里的数据源用列表上的短名；其余标准类型用类型的中文名；厂商私有和不认识的用系统给的名字（[shortSensorName]）。 */
internal fun titleOf(key: SourceKey, typeInfo: SensorTypeInfo?, stringType: String = ""): DetailTitle = when (key) {
    is SourceKey.Builtin -> DetailTitle.Res(key.id.shortTitle)
    is SourceKey.Sensor -> typeInfo?.let { DetailTitle.Res(it.title) } ?: DetailTitle.Raw(shortSensorName(key.name, stringType))
}

/**
 * 厂商私有传感器的短名字：字符串类型「com.vendor.sensor.amd_lite」去掉「sensor.」和它前面的，剩「amd_lite」。
 * 没有按这种写法来的用系统名称 [name]。全名在资料卡的「型号」里。
 */
fun shortSensorName(name: String, stringType: String): String {
    val tail = stringType.trim().substringAfter(".sensor.", "").trim()
    return tail.ifEmpty { name.trim() }.ifEmpty { stringType.trim() }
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

/** 传感器来自哪里（硬件 / 融合 / 厂商私有 / 未知），和导出清单的「来历」一致。 */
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
    // 一条读数里有几个不同的量时，系统报的量程、分辨率说不清是哪一个的，不列
    val single = layout.panel != PanelKind.CCT
    if (single && info.maximumRange.validPositive()) {
        add(
            InfoField(
                InfoKind.RANGE,
                InfoValue.Quantity(DetailFormat.hardware(info.maximumRange), layout.unit, layout.rangeStyle),
            ),
        )
    }
    if (single && info.resolution.validPositive()) {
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
 * 哪几项放在页面的资料卡里：型号、厂商、采样率（不是持续上报的写上报方式）、量程、分辨率。
 *
 * @param raw 看原始数组的页面（厂商私有、不认识的类型）：第三行是类型编号。
 */
fun cardFields(fields: List<InfoField>, raw: Boolean): List<InfoField> {
    val continuous = fields.any { it.kind == InfoKind.REPORTING && it.value == InfoValue.Res(ReportingMode.CONTINUOUS.label) }
    val order = listOfNotNull(
        InfoKind.NAME, InfoKind.VENDOR, InfoKind.TYPE_NUMBER.takeIf { raw },
        if (continuous) InfoKind.RATE else InfoKind.REPORTING,
        InfoKind.RANGE, InfoKind.RESOLUTION,
    )
    return order.mapNotNull { kind -> fields.firstOrNull { it.kind == kind } }
}

/** 图上不画、列在资料卡里的分量（未校准传感器的偏差估计、航向精度、测色温时的照度）。 */
data class ExtraValue(val index: Int, @StringRes val meaning: Int?, val value: Float, @StringRes val unit: Int? = null)

fun hasExtras(layout: SensorLayout): Boolean = layout.extrasFrom != SensorLayout.NO_EXTRAS || layout.panel == PanelKind.CCT

fun extraValues(layout: SensorLayout, values: List<Float>): List<ExtraValue> {
    val indices = if (layout.panel == PanelKind.CCT) CctValues.LUX..CctValues.LUX else layout.extrasFrom until values.size
    val unit = if (layout.panel == PanelKind.CCT) R.string.unit_lux else layout.unit
    return indices.filter { it in values.indices }.map { ExtraValue(it, layout.cellMeanings.getOrNull(it), values[it], unit) }
}

/** 一个分量一行时列几行，也是历史保存几个分量。 */
fun laneCount(size: Int): Int = size.coerceIn(1, SensorLayouts.MAX_LANES)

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

// ── 页面状态 ──

/**
 * 传感器数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property gauge 主区画哪个小仪表。
 * @property blocker 读不到读数的原因；能读时为 null。
 * @property reading 最近一条读数；还没有时为 null。离开页面再回来时保留上一次的，直到新读数到来。
 * @property panel 主读数区（大数字、三轴数值、小仪表）用的平滑后的分量（见 [smoothingFor]）；
 *   这种传感器不平滑、或者还没有读数时为 null，主读数区用原始读数。图表总是原始读数。
 * @property fields 硬件信息：常用的几项在资料卡里（[cardFields]），其余在说明卡里。
 */
data class SensorDetailUiState(
    val title: DetailTitle,
    val layout: SensorLayout,
    val typeNumber: Int = 0,
    val gauge: SourceGauge = SourceGauge.of(typeNumber),
    val blocker: Blocker? = null,
    val reading: LiveReading? = null,
    val panel: List<Float>? = null,
    val fields: List<InfoField> = emptyList(),
    val tools: List<ToolChip> = emptyList(),
) {
    /** 主读数区显示的分量：平滑后的，不平滑时是原始读数。 */
    val panelValues: List<Float>? get() = panel ?: reading?.values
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

/** 按键、类型和系统报告的硬件信息（本机没有时为 null）拼出 [SensorStatic]。[supported]：本机的硬件够不够用某个工具。 */
internal fun sensorStatic(
    key: SourceKey,
    type: Int,
    typeInfo: SensorTypeInfo?,
    info: SensorHardwareInfo?,
    catalog: ToolCatalog,
    supported: (Tool) -> Boolean,
): SensorStatic {
    val layout = SensorLayouts.of(key, type, typeInfo, info?.maximumRange)
    return SensorStatic(
        title = titleOf(key, typeInfo, info?.stringType.orEmpty()),
        layout = layout,
        info = info,
        type = type,
        kind = sensorKindOf(type, typeInfo),
        basedOn = typeInfo?.takeIf { it.composite }?.basedOn?.mapNotNull { SensorTypes[it]?.title }.orEmpty(),
        permission = typeInfo?.permission,
        tools = if (layout.showTools) {
            toolChips(key.builtinId?.let(catalog::usingSource) ?: typeInfo?.tools?.map { catalog[it] }.orEmpty(), supported)
        } else {
            emptyList()
        },
        showIdentity = key !is SourceKey.Builtin,
    )
}

/**
 * 记着上一次拼好的硬件信息：它只跟采样率、精度、数组长度走，读数每秒变几十次时不用每次都重拼。
 * 一个页面一份，只在拼状态的那一个协程里用。
 */
class InfoFieldsMemo {
    private val steady = SteadyRate()
    private var rate: Float? = null
    private var accuracy: SensorAccuracy? = null
    private var size = -1
    private var fields: List<InfoField>? = null

    fun of(static: SensorStatic, info: SensorHardwareInfo, live: LiveReading?): List<InfoField> {
        val rate = steady.of(live?.sampleRateHz)
        val size = live?.values?.size ?: 0
        val same = rate == this.rate && live?.accuracy == accuracy && size == this.size
        fields?.takeIf { same }?.let { return it }
        this.rate = rate
        accuracy = live?.accuracy
        this.size = size
        return sensorInfoFields(info, static.layout, static.kind, static.basedOn, live?.copy(sampleRateHz = rate), static.showIdentity)
            .also { fields = it }
    }
}

/**
 * 合成页面状态。纯函数，单元测试覆盖。
 *
 * @param panel 主读数区平滑后的分量；不平滑时为 null。读不到数（有 [Blocker]）时和读数一起丢掉。
 * @param memo 接着上一次拼时给，见 [InfoFieldsMemo]。
 */
fun SensorStatic.reduce(
    status: SensorStatus?,
    reading: SensorReading?,
    panel: List<Float>? = null,
    memo: InfoFieldsMemo = InfoFieldsMemo(),
): SensorDetailUiState {
    val blocker = blockerOf(info != null, status, info?.reportingMode, permission)
    val live = reading?.takeIf { blocker == null }?.toLive()
    return SensorDetailUiState(
        title = title,
        layout = layout,
        typeNumber = type,
        gauge = SourceGauge.of(type, info?.stringType.orEmpty()),
        blocker = blocker,
        reading = live,
        panel = panel?.takeIf { live != null },
        fields = info?.let { memo.of(this, it, live) }.orEmpty(),
        tools = tools,
    )
}
