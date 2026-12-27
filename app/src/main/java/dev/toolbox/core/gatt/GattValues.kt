package dev.toolbox.core.gatt

import java.math.BigDecimal
import java.math.BigInteger
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale
import java.util.UUID

data class GattField(val label: String, val value: String, val unit: String? = null)

private fun ByteArray.little() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.u8() = get().toInt() and 0xff
private fun ByteBuffer.u16() = short.toInt() and 0xffff
private fun ByteBuffer.u32() = int.toLong() and 0xffffffffL
private fun decimal(value: Double) = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
private fun hex16(value: Int) = "0x%04X".format(Locale.ROOT, value)

private fun ByteArray.text(charset: Charset): String? = try {
    charset.newDecoder().decode(ByteBuffer.wrap(this)).toString()
} catch (_: CharacterCodingException) {
    null
}

/** Bluetooth SIG GATT Specification Supplement §2.1.1。特殊码是整字匹配，其他指数可使用同一尾数。 */
fun ieee11073Float(bytes: ByteArray, offset: Int): Double? {
    if (offset < 0 || offset > bytes.size - 4) return null
    val raw = bytes.little().getInt(offset)
    if (raw in 0x007ffffe..0x00800002) return null
    val mantissa = (raw shl 8) shr 8
    return BigDecimal.valueOf(mantissa.toLong()).scaleByPowerOfTen(raw shr 24).toDouble()
}

/** 医疗设备的 16 位十进制浮点，指数与尾数都是有符号补码。 */
fun ieee11073SFloat(bytes: ByteArray, offset: Int): Double? {
    if (offset < 0 || offset > bytes.size - 2) return null
    val raw = bytes.little().getShort(offset).toInt() and 0xffff
    if (raw in 0x07fe..0x0802) return null
    val mantissa = (raw shl 20) shr 20
    return BigDecimal.valueOf(mantissa.toLong()).scaleByPowerOfTen(raw.toShort().toInt() shr 12).toDouble()
}

/** 列出完整字节值可采用的表示。数值解释使用与输入长度相符的类型。 */
fun rawViews(value: ByteArray): List<GattField> = buildList {
    add(GattField("十六进制", value.toHexString(HexFormat { upperCase = true; bytes.byteSeparator = " " })))
    val printable = value.text(Charsets.UTF_8)
    if (!printable.isNullOrEmpty() && printable.none(Char::isISOControl)) add(GattField("UTF-8", printable))
    if (value.size in listOf(1, 2, 4)) {
        val bytes = value.reversedArray()
        val bits = value.size * 8
        add(GattField("uint$bits", BigInteger(1, bytes).toString()))
        add(GattField("sint$bits", BigInteger(bytes).toString()))
        if (bits == 32) add(GattField("float32", value.little().float.toString()))
    }
}

private fun ByteBuffer.dateTime(): String {
    val year = u16()
    val month = u8()
    val day = u8()
    val hour = u8()
    val minute = u8()
    val second = u8()
    require((year == 0 || year in 1582..9999) && month <= 12 && day <= 31)
    require(hour <= 23 && minute <= 59 && second <= 59)
    if (month > 0 && day > 0) {
        // 年份未知时允许 2 月 29 日。
        require(day <= java.time.YearMonth.of(if (year == 0) 2000 else year, month).lengthOfMonth())
    }
    fun part(number: Int, width: Int) = if (number == 0) "?".repeat(width) else number.toString().padStart(width, '0')
    return "%s-%s-%s %02d:%02d:%02d".format(Locale.ROOT, part(year, 4), part(month, 2), part(day, 2), hour, minute, second)
}

private fun ByteBuffer.heartRate() = buildList {
    val flags = u8()
    val bpm = if (flags and 1 == 0) u8() else u16()
    add(GattField("心率", bpm.toString(), "次/分"))
    val contact = when {
        flags and 4 == 0 -> "不支持检测"
        flags and 2 != 0 -> "已接触"
        else -> "未接触"
    }
    add(GattField("传感器接触", contact))
    if (flags and 8 != 0) add(GattField("累计能量消耗", u16().toString(), "kJ"))
    if (flags and 16 != 0) {
        require(remaining() >= 2)
        while (hasRemaining()) add(GattField("RR 间期", decimal(u16() / 1024.0), "s"))
    }
}

private fun ByteBuffer.thermometer() = buildList {
    val flags = u8()
    val bytes = ByteArray(4)
    get(bytes)
    val temperature = ieee11073Float(bytes, 0)
    add(GattField("体温", temperature?.let(::decimal) ?: "未知", if (flags and 1 == 0) "°C" else "°F"))
    if (flags and 2 != 0) add(GattField("测量时间", dateTime()))
    if (flags and 4 != 0) {
        val types = listOf("保留", "腋窝", "全身", "耳", "指端", "胃肠道", "口腔", "直肠", "足趾", "鼓膜")
        val type = u8()
        add(GattField("测温部位", types.getOrNull(type) ?: type.toString()))
    }
}

private fun ByteBuffer.cycling() = buildList {
    val flags = u8()
    if (flags and 1 != 0) {
        add(GattField("累计车轮转数", u32().toString(), "转"))
        add(GattField("上次车轮事件时间", decimal(u16() / 1024.0), "s"))
    }
    if (flags and 2 != 0) {
        add(GattField("累计曲柄转数", u16().toString(), "转"))
        add(GattField("上次曲柄事件时间", decimal(u16() / 1024.0), "s"))
    }
}

private fun ByteBuffer.running() = buildList {
    val flags = u8()
    add(GattField("瞬时速度", decimal(u16() / 256.0), "m/s"))
    add(GattField("瞬时步频", u8().toString(), "步/分"))
    if (flags and 1 != 0) add(GattField("瞬时步幅", decimal(u16() / 100.0), "m"))
    if (flags and 2 != 0) add(GattField("累计距离", decimal(u32() / 10.0), "m"))
    add(GattField("运动状态", if (flags and 4 == 0) "步行" else "跑步"))
}

private fun ByteBuffer.currentTime() = buildList {
    add(GattField("日期时间", dateTime()))
    val weekdays = listOf("未知", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
    add(GattField("星期", weekdays.getOrNull(u8()) ?: throw IllegalArgumentException()))
    add(GattField("秒的小数部分", decimal(u8() / 256.0), "s"))
    val flags = u8()
    val reasons = listOf("手动设置", "外部时间参考", "时区变更", "夏令时变更")
    add(GattField("调整原因", reasons.filterIndexed { bit, _ -> flags and (1 shl bit) != 0 }.joinToString("、").ifEmpty { "无" }))
}

/**
 * 按 Bluetooth SIG GATT Specification Supplement 中同名特征及 HRS、HTS、CSCS、RSCS、CTS 的字段顺序解码。
 * 未收录、截断或字段长度矛盾时返回 null，供调用方显示原始字节。
 */
fun parseCharacteristic(uuid: UUID, value: ByteArray): List<GattField>? {
    val id = uuid.shortOrNull() ?: return null
    if (id in 0x2a24..0x2a29 || id == 0x2a00) {
        val text = value.text(Charsets.UTF_8) ?: return null
        return listOf(GattField(GattNames.characteristic(uuid)?.chinese ?: "文本", text))
    }
    val b = value.little()
    return try {
        val fields = when (id) {
            0x2a01 -> {
                val raw = b.u16()
                listOf(GattField("外观", hex16(raw)), GattField("类别", (raw ushr 6).toString()),
                    GattField("子类别", (raw and 63).toString()))
            }
            0x2a19 -> listOf(GattField("电量", b.u8().let { if (it <= 100) it.toString() else "未知" }, "%"))
            0x2a1c -> b.thermometer()
            0x2a2b -> b.currentTime()
            0x2a37 -> b.heartRate()
            0x2a38 -> {
                val places = listOf("其他", "胸口", "手腕", "手指", "手", "耳垂", "脚")
                listOf(GattField("佩戴部位", places.getOrNull(b.u8()) ?: return null))
            }
            0x2a50 -> {
                val source = when (val code = b.u8()) { 1 -> "Bluetooth SIG"; 2 -> "USB-IF"; else -> code.toString() }
                listOf(GattField("厂商编号来源", source), GattField("厂商编号", hex16(b.u16())),
                    GattField("产品编号", hex16(b.u16())), GattField("产品版本", hex16(b.u16())))
            }
            0x2a53 -> b.running()
            0x2a5b -> b.cycling()
            0x2afb -> listOf(GattField("照度", (b.u16() or (b.u8() shl 16)).let { if (it == 0xffffff) "未知" else decimal(it / 100.0) }, "lx"))
            0x2a6d -> listOf(GattField("气压", decimal(b.u32() / 10.0), "Pa"))
            0x2a6e -> listOf(GattField("温度", b.short.toInt().let { if (it < -27315) "未知" else decimal(it / 100.0) }, "°C"))
            0x2a6f -> listOf(GattField("湿度", b.u16().let { if (it > 10000) "未知" else decimal(it / 100.0) }, "%"))
            else -> return null
        }
        fields.takeUnless { b.hasRemaining() }
    } catch (_: BufferUnderflowException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private val presentationUnits = mapOf(
    0x2701 to "m", 0x2702 to "kg", 0x2703 to "s", 0x2704 to "A", 0x2705 to "K",
    0x2712 to "m/s", 0x2722 to "Hz", 0x2724 to "Pa", 0x2725 to "J", 0x2726 to "W",
    0x2728 to "V", 0x272f to "°C", 0x2731 to "lx", 0x2760 to "min", 0x2761 to "h",
    0x2781 to "mmHg", 0x27a6 to "km/h", 0x27a8 to "转/分", 0x27ac to "°F",
    0x27ad to "%", 0x27af to "次/分",
)

private fun presentationInteger(bytes: ByteArray, format: Int): BigInteger? {
    val widths = listOf(0, 1, 2, 4, 8, 12, 16, 24, 32, 48, 64, 128, 8, 12, 16, 24, 32, 48, 64, 128)
    val bits = widths[format]
    if (bytes.size != (bits + 7) / 8) return null
    val modulus = BigInteger.ONE.shiftLeft(bits)
    val number = BigInteger(1, bytes.reversedArray()).and(modulus - BigInteger.ONE)
    return if (format >= 0x0c && number.testBit(bits - 1)) number - modulus else number
}

/** Core Vol 3, Part G §3.3.3.5。指数只作用于整数。未知单位保留 SIG 编号，复合结构交由原始视图展示。 */
fun parseWithPresentationFormat(value: ByteArray, format: ByteArray): GattField? {
    if (format.size != 7) return null
    val descriptor = format.little()
    val type = descriptor.u8()
    val exponent = descriptor.get().toInt()
    val unitId = descriptor.u16()
    val unit = if (unitId == 0x2700 || unitId == 0) null else presentationUnits[unitId] ?: hex16(unitId)
    val result = when (type) {
        0x01 -> when (value.singleOrNull()?.toInt()) { 0 -> "否"; 1 -> "是"; else -> null }
        in 0x02..0x13 -> presentationInteger(value, type)?.toBigDecimal()?.scaleByPowerOfTen(exponent)
            ?.stripTrailingZeros()?.toPlainString()
        0x14 -> if (value.size == 4) value.little().float.toString() else null
        0x15 -> if (value.size == 8) value.little().double.toString() else null
        0x16 -> if (value.size == 2) ieee11073SFloat(value, 0)?.let(::decimal) else null
        0x17 -> if (value.size == 4) ieee11073Float(value, 0)?.let(::decimal) else null
        0x18 -> if (value.size == 4) value.little().run { hex16(u16()) + " / " + hex16(u16()) } else null
        0x19 -> value.text(Charsets.UTF_8)
        0x1a -> value.text(Charsets.UTF_16LE)
        else -> null
    } ?: return null
    return GattField("特征值", result, unit)
}
