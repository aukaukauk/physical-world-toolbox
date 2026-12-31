package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorExtras
import dev.toolbox.core.tr
import java.math.BigDecimal

/**
 * 「导出清单」的文件内容：整份传感器清单一个 CSV（纯函数，单元测试覆盖）。
 *
 * 格式和录制记录的 CSV 一样：UTF-8 带 BOM、CRLF 换行，Excel、Numbers、WPS 能直接打开。第一行是表头，
 * 之后每个传感器一行，按清单原来的顺序，开头不夹说明文字。只在发生某件事时触发的、厂商私有的也都在里面。
 * 厂商没填、读不到的格子留空，不写 0。
 *
 * 最后两列是设备型号和系统版本，每行都一样：几台手机的清单合到一张表里也分得清，文件被改名也不丢。
 * 只写厂商、型号、Android 版本这类设备信息，不写序列号、IMEI 之类的标识。
 */
object SensorListCsv {

    /** 设备信息（`Build.MANUFACTURER`、`Build.MODEL`、`Build.VERSION`）。 */
    data class Device(val manufacturer: String, val model: String, val release: String, val sdkInt: Int) {
        /** 「Google Pixel 7」；型号里已经带厂商名时不重复。 */
        val name: String
            get() {
                val m = model.trim()
                val brand = manufacturer.trim()
                return if (brand.isEmpty() || m.startsWith(brand, ignoreCase = true)) m else "$brand $m"
            }

        /** 「Android 14（API 34）」。 */
        val system: String get() = tr("Android ${release.trim()}（API $sdkInt）", "Android ${release.trim()} (API $sdkInt)")
    }

    val HEADER: List<String> get() = listOf(
        tr("名称", "Name"), tr("厂商", "Vendor"), tr("类型", "Type"), tr("类型编号", "Type number"), tr("字符串类型", "String type"), tr("来历", "Origin"), tr("版本", "Version"),
        tr("量程", "Range"), tr("分辨率", "Resolution"), tr("单位", "Unit"), tr("功耗 (mA)", "Power (mA)"),
        tr("最快采样间隔 (µs)", "Min sampling interval (µs)"), tr("最慢采样间隔 (µs)", "Max sampling interval (µs)"), tr("标称最高采样率 (Hz)", "Nominal max sample rate (Hz)"),
        tr("FIFO 预留 (条)", "FIFO reserved (events)"), tr("FIFO 最多 (条)", "FIFO max (events)"),
        tr("唤醒", "Wake-up"), tr("上报方式", "Reporting"), tr("外接", "External"), tr("设备", "Device"), tr("系统版本", "System version"),
    )

    /**
     * @param sensors 清单（[dev.toolbox.core.source.HardwareInventory.sensors]）。
     * @param extras 清单里没有的几项参数；读不到的为 null，那几列留空。
     * @param text 取字符串资源（类型的中文名、来历、上报方式、唤醒的写法），页面传 `resources::getString`。
     */
    fun build(sensors: List<SensorEntry>, extras: (SensorEntry) -> SensorExtras?, device: Device, text: (Int) -> String): String = buildString {
        append('\uFEFF')
        appendRow(HEADER)
        for (e in sensors) appendRow(row(e, extras(e), device, text))
    }

    /** 一个传感器的各格，和 [HEADER] 一一对应。 */
    fun row(e: SensorEntry, extras: SensorExtras?, device: Device, text: (Int) -> String): List<String> {
        val info = e.info
        return listOf(
            e.name,
            e.vendor,
            e.typeInfo?.title?.let(text).orEmpty(),
            e.type.toString(),
            e.stringType,
            text(e.kind.label),
            info.version.toString(),
            number(info.maximumRange),
            number(info.resolution),
            e.typeInfo?.unit?.let(text).orEmpty(),
            number(info.powerMilliAmps),
            info.minDelayMicros.takeIf { it > 0 }?.toString().orEmpty(),
            extras?.maxDelayMicros?.takeIf { it > 0 }?.toString().orEmpty(),
            e.nominalRateHz?.let(::number).orEmpty(),
            extras?.fifoReserved?.toString().orEmpty(),
            extras?.fifoMax?.toString().orEmpty(),
            text(e.wakeLabel),
            text(e.reportingMode.label),
            extras?.let { text(if (it.dynamic) R.string.sensorlist_csv_yes else R.string.sensorlist_csv_no) }.orEmpty(),
            device.name,
            device.system,
        )
    }

    /** 厂商填的浮点数原样写出（不用指数写法、不补 0）：「78.4532」「0.0023956299」「0」。非有限值留空。 */
    fun number(value: Float): String {
        if (!value.isFinite()) return ""
        if (value == 0f) return "0"
        return BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
    }

    private fun StringBuilder.appendRow(fields: List<String>) {
        fields.joinTo(this, ",", transform = ::csvField)
        append("\r\n")
    }
}

/** 「唤醒」一项怎么写：两个版本都有、唤醒型、非唤醒型。 */
@get:StringRes
internal val SensorEntry.wakeLabel: Int
    get() = when {
        hasWakeUpVariant -> R.string.sensorlist_wakeup_both
        isWakeUp -> R.string.sensorlist_wakeup_yes
        else -> R.string.sensorlist_wakeup_no
    }
