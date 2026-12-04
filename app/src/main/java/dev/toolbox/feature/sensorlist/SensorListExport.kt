package dev.toolbox.feature.sensorlist

import androidx.annotation.StringRes
import dev.toolbox.R
import java.math.BigDecimal

/**
 * 「导出列表」的文件内容：整份传感器清单一个 CSV（纯函数，单元测试覆盖）。
 *
 * 格式和录制记录的 CSV 一样：UTF-8 带 BOM、CRLF 换行，Excel、Numbers、WPS 能直接打开。第一行是表头，
 * 之后每个传感器一行，按清单原来的顺序（不管页面上的搜索、分组、排序），开头不夹说明文字。
 * 列和页面上「展开参数」里的一样；厂商没填、读不到的格子留空，不写 0。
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
        val system: String get() = "Android ${release.trim()}（API $sdkInt）"
    }

    val HEADER: List<String> = listOf(
        "名称", "厂商", "类型", "类型编号", "字符串类型", "来历", "版本",
        "量程", "分辨率", "单位", "功耗 (mA)",
        "最快采样间隔 (µs)", "最慢采样间隔 (µs)", "标称最高采样率 (Hz)",
        "FIFO 预留 (条)", "FIFO 最多 (条)",
        "唤醒", "上报方式", "外接", "设备", "系统版本",
    )

    /**
     * @param items 清单的全部行（[SensorListItem.extras] 为 null 时那几列留空）。
     * @param text 取字符串资源（类型的中文名、来历、上报方式、唤醒的写法），页面传 `resources::getString`。
     */
    fun build(items: List<SensorListItem>, device: Device, text: (Int) -> String): String = buildString {
        append('\uFEFF')
        appendRow(HEADER)
        for (item in items.sortedBy { it.index }) appendRow(row(item, device, text))
    }

    /** 一个传感器的各格，和 [HEADER] 一一对应。 */
    fun row(item: SensorListItem, device: Device, text: (Int) -> String): List<String> {
        val e = item.entry
        val info = e.info
        val extras = item.extras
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
            text(wakeLabel(e.hasWakeUpVariant, e.isWakeUp)),
            text(e.reportingMode.label),
            extras?.let { text(if (it.dynamic) R.string.sensorlist_csv_yes else R.string.sensorlist_csv_no) }.orEmpty(),
            device.name,
            device.system,
        )
    }

    @StringRes
    private fun wakeLabel(hasVariant: Boolean, wakeUp: Boolean): Int = when {
        hasVariant -> R.string.sensorlist_detail_wakeup_both
        wakeUp -> R.string.sensorlist_detail_wakeup_yes
        else -> R.string.sensorlist_detail_wakeup_no
    }

    /** 厂商填的浮点数原样写出（不用指数写法、不补 0）：「78.4532」「0.0023956299」「0」。非有限值留空。 */
    fun number(value: Float): String {
        if (!value.isFinite()) return ""
        if (value == 0f) return "0"
        return BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
    }

    /** 含逗号、引号、换行的格子用引号包起来，里面的引号写两遍（RFC 4180）。 */
    fun escape(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else {
            field
        }

    private fun StringBuilder.appendRow(fields: List<String>) {
        fields.joinTo(this, ",", transform = ::escape)
        append("\r\n")
    }
}
