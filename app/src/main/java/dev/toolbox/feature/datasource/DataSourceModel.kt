package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneInfo
import dev.toolbox.feature.category.ToolCardUi

/** 硬件信息卡里的一项。 */
enum class HardwareFieldKind(@StringRes val label: Int, val numeric: Boolean) {
    NAME(R.string.datasource_info_name, false),
    VENDOR(R.string.datasource_info_vendor, false),
    RANGE(R.string.datasource_info_range, true),
    RESOLUTION(R.string.datasource_info_resolution, true),
    AUDIO_SOURCE(R.string.datasource_info_audio_source, false),
}

/** 硬件信息的一项。数值项（[HardwareFieldKind.numeric]）已经格式化，界面再接上数据源的单位。 */
data class HardwareField(val kind: HardwareFieldKind, val value: String)

/**
 * 系统报告的硬件信息里，有效的那几项。无效的（空字符串、0、负数、非有限值）整项不出现，不用占位符
 * （PRD「硬件检测」：拿到无效值的字段不显示）。纯函数，单元测试覆盖。
 */
fun hardwareFields(info: SourceInfo?): List<HardwareField> {
    if (info == null) return emptyList()
    return buildList {
        info.name.trim().takeIf { it.isNotEmpty() }?.let { add(HardwareField(HardwareFieldKind.NAME, it)) }
        info.vendor.trim().takeIf { it.isNotEmpty() }?.let { add(HardwareField(HardwareFieldKind.VENDOR, it)) }
        when (info) {
            is SensorHardwareInfo -> {
                info.maximumRange.takeIf(::isValidPositive)?.let {
                    add(HardwareField(HardwareFieldKind.RANGE, SourceFormat.hardwareNumber(it)))
                }
                info.resolution.takeIf(::isValidPositive)?.let {
                    add(HardwareField(HardwareFieldKind.RESOLUTION, SourceFormat.hardwareNumber(it)))
                }
            }
            is MicrophoneInfo -> {
                info.audioSourceName.trim().takeIf { it.isNotEmpty() }?.let {
                    add(HardwareField(HardwareFieldKind.AUDIO_SOURCE, it))
                }
            }
        }
    }
}

private fun isValidPositive(v: Float) = v.isFinite() && v > 0f

/**
 * 接近传感器的远近。多数手机只报两档：近时报 0（或很小的值），远时报量程最大值。
 * 读数小于量程即为「近」；量程无效时判断不了，返回 null，界面只显示数值。
 */
fun proximityIsNear(distance: Float, maximumRange: Float?): Boolean? {
    if (maximumRange == null || !isValidPositive(maximumRange) || !distance.isFinite()) return null
    return distance < maximumRange
}

/** 界面要显示的一条传感器读数（已经降频）。 */
data class SensorLiveUi(
    /** 各分量：三轴数据源是 x、y、z，单值数据源只有一个。 */
    val axes: List<Float>,
    /** 三轴数据源的合成值；单值数据源为 null。 */
    val magnitude: Float?,
    /** 最近一秒的实测采样率；「变了才报」的传感器读数不变时为 null。 */
    val sampleRateHz: Float?,
    val accuracy: SensorAccuracy,
)

fun SensorReading.toLive(id: DataSourceId): SensorLiveUi {
    val count = if (id.axes == 3) 3 else 1
    return SensorLiveUi(
        axes = List(count) { values.getOrElse(it) { 0f } },
        magnitude = if (id.axes == 3) SensorMath.magnitude(values) else null,
        sampleRateHz = sampleRateHz,
        accuracy = accuracy,
    )
}

/** 麦克风的电平（已经降频）。 */
data class AudioLiveUi(val levelDbfs: Float, val sampleRateHz: Int)

data class DataSourceUiState(
    val source: DataSourceId,
    /** 本机是否有这个数据源。 */
    val present: Boolean,
    /** 是否要先拿到麦克风权限（只有麦克风页）。 */
    val needsMicrophone: Boolean = false,
    val hardware: List<HardwareField> = emptyList(),
    /** 系统按「变了才报」上报：读数不变时没有采样率可言。 */
    val reportsOnChange: Boolean = false,
    /** 接近传感器的量程，用来判断远近。 */
    val proximityMaxRange: Float? = null,
    /** 读取这个数据源的工具。 */
    val tools: List<ToolCardUi> = emptyList(),
    /** 最新的传感器读数；还没有读数时为 null。 */
    val sensor: SensorLiveUi? = null,
    /** 最新的麦克风电平；没有权限或还没有数据时为 null。 */
    val audio: AudioLiveUi? = null,
    /** 麦克风打不开或中途断了；页面说明原因并给「重试」。 */
    val micFailure: MicFailure? = null,
)

/**
 * 硬件信息里的「音源」一项换成实际打开的音源（[actualSourceName]）。打开之前不知道会用哪个
 * （声明支持「未处理」的机型也可能打开失败退到「语音识别」），这时值为空，界面显示「—」。
 */
fun withActualAudioSource(fields: List<HardwareField>, actualSourceName: String?): List<HardwareField> =
    fields.filter { it.kind != HardwareFieldKind.AUDIO_SOURCE } +
        HardwareField(HardwareFieldKind.AUDIO_SOURCE, actualSourceName.orEmpty())

/**
 * 麦克风页的状态：最新电平 + 麦克风状态。出了问题时不给电平（replay 里的最后一帧不算在读），
 * 带上原因；「音源」一项只写实际打开的那个。纯函数，单元测试覆盖。
 */
fun microphoneState(base: DataSourceUiState, audio: AudioLiveUi?, status: MicStatus): DataSourceUiState {
    val failure = (status as? MicStatus.Failed)?.reason
    return base.copy(
        audio = if (failure != null) null else audio,
        micFailure = failure,
        hardware = withActualAudioSource(base.hardware, (status as? MicStatus.Running)?.sourceName),
    )
}

internal fun SourceInfo?.reportsOnChange(): Boolean =
    (this as? SensorHardwareInfo)?.reportingMode == ReportingMode.ON_CHANGE
