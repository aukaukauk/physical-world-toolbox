package dev.toolbox.feature.irremote

import dev.toolbox.core.fixed
import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.ir.parsePronto
import dev.toolbox.core.ir.toPronto
import dev.toolbox.core.tr
import java.util.Locale
import kotlin.math.abs

// ── 自定义码的字段范围和输入解析 ──

/** 每种协议地址、命令的位数，和 [IrEncoder] 的校验一致（单元测试逐个协议核对边界）。 */
object IrFieldLimits {
    fun addressBits(protocol: IrProtocol): Int = when (protocol) {
        IrProtocol.NEC_EXTENDED -> 16
        IrProtocol.SONY20 -> 13
        IrProtocol.SONY12, IrProtocol.RC5 -> 5
        else -> 8
    }

    fun commandBits(protocol: IrProtocol): Int = when (protocol) {
        IrProtocol.SONY12, IrProtocol.SONY15, IrProtocol.SONY20, IrProtocol.RC5 -> 7
        else -> 8
    }

    fun max(bits: Int): Int = (1 shl bits) - 1

    /** 十六进制要写几位：8 位写两位，13、16 位写四位，5、7 位写两位。 */
    fun hexDigits(bits: Int): Int = (bits + 3) / 4
}

/** 输入的进制。 */
enum class NumberBase { HEX, DEC }

/** 一个数值字段的解析结果。 */
sealed interface FieldResult {
    data class Ok(val value: Int) : FieldResult
    data object Empty : FieldResult
    data object Invalid : FieldResult
    data class OutOfRange(val max: Int) : FieldResult
}

private val hexBody = Regex("[0-9A-Fa-f]{1,8}")
private val decBody = Regex("[0-9]{1,10}")

/** 十六进制可以带 0x 前缀；十进制只收数字。前后空白忽略。 */
fun parseField(text: String, base: NumberBase, max: Int): FieldResult {
    val t = text.trim()
    if (t.isEmpty()) return FieldResult.Empty
    val value: Long = when (base) {
        NumberBase.HEX -> {
            val body = if (t.startsWith("0x") || t.startsWith("0X")) t.substring(2) else t
            if (!hexBody.matches(body)) return FieldResult.Invalid
            body.toLong(16)
        }
        NumberBase.DEC -> {
            if (!decBody.matches(t)) return FieldResult.Invalid
            t.toLong()
        }
    }
    return if (value > max) FieldResult.OutOfRange(max) else FieldResult.Ok(value.toInt())
}

/** 按进制写出一个值：十六进制补足位数、大写，不带前缀（前缀在界面上单独显示）。 */
fun formatField(value: Int, base: NumberBase, bits: Int): String = when (base) {
    NumberBase.HEX -> value.toString(16).uppercase(Locale.ROOT).padStart(IrFieldLimits.hexDigits(bits), '0')
    NumberBase.DEC -> value.toString()
}

/** 「0x00–0xFF（0–255）」 */
fun formatRange(bits: Int): String {
    val max = IrFieldLimits.max(bits)
    return tr("0x${formatField(0, NumberBase.HEX, bits)}–0x${formatField(max, NumberBase.HEX, bits)}（0–$max）", "0x${formatField(0, NumberBase.HEX, bits)}–0x${formatField(max, NumberBase.HEX, bits)} (0–$max)")
}

/** 自定义码的输入（界面上的原文）。 */
data class CustomCodeInput(
    val protocol: IrProtocol = IrProtocol.NEC,
    val base: NumberBase = NumberBase.HEX,
    val address: String = "",
    val command: String = "",
) {
    val addressBits: Int get() = IrFieldLimits.addressBits(protocol)
    val commandBits: Int get() = IrFieldLimits.commandBits(protocol)
    val addressResult: FieldResult get() = parseField(address, base, IrFieldLimits.max(addressBits))
    val commandResult: FieldResult get() = parseField(command, base, IrFieldLimits.max(commandBits))

    /** 两个字段都有效时的码；否则 null。 */
    val code: IrCode?
        get() {
            val a = addressResult as? FieldResult.Ok ?: return null
            val c = commandResult as? FieldResult.Ok ?: return null
            return IrCode(protocol, a.value, c.value)
        }

    /** 换进制：有效的值换写法，无效的原样留着让用户改。 */
    fun withBase(next: NumberBase): CustomCodeInput {
        if (next == base) return this
        fun convert(text: String, result: FieldResult, bits: Int) =
            if (result is FieldResult.Ok) formatField(result.value, next, bits) else text
        return copy(
            base = next,
            address = convert(address, addressResult, addressBits),
            command = convert(command, commandResult, commandBits),
        )
    }
}

/** 编码一个码；字段越界时 [IrEncoder] 抛异常，这里换成 null（界面已经先校验过）。 */
fun encodeOrNull(code: IrCode, toggle: Boolean = false): IrPattern? =
    runCatching { IrEncoder.encode(code, toggle) }.getOrNull()

/** 自定义码的格式：按某种协议填地址和命令，或者粘贴一段 Pronto 码。 */
sealed interface CustomFormat {
    data class Protocol(val protocol: IrProtocol) : CustomFormat
    data object Pronto : CustomFormat
}

/**
 * 页面上那六块，顺序就是显示的顺序。一块里有几种格式时，下面再出一行选细分；[FILE] 是导入的遥控器文件，没有格式。
 * 每种协议必须正好归在一块里（单元测试核对），以后加协议时要记得放进去。
 */
enum class CodeSource(val formats: List<CustomFormat>) {
    NEC(protocols(IrProtocol.NEC, IrProtocol.NEC_EXTENDED)),
    SAMSUNG(protocols(IrProtocol.SAMSUNG32)),
    SONY(protocols(IrProtocol.SONY12, IrProtocol.SONY15, IrProtocol.SONY20)),
    RC(protocols(IrProtocol.RC5, IrProtocol.RC6_MODE0)),
    PRONTO(listOf(CustomFormat.Pronto)),
    FILE(emptyList()),
    ;

    companion object {
        /** 这种格式归在哪一块。 */
        fun of(format: CustomFormat): CodeSource = entries.first { format in it.formats }
    }
}

private fun protocols(vararg p: IrProtocol): List<CustomFormat> = p.map { CustomFormat.Protocol(it) }

// ── Pronto ──

sealed interface ProntoResult {
    data object Empty : ProntoResult
    data class Error(val reason: String) : ProntoResult
    data class Ok(val pattern: IrPattern) : ProntoResult
}

fun checkPronto(text: String): ProntoResult {
    if (text.isBlank()) return ProntoResult.Empty
    return try {
        ProntoResult.Ok(parsePronto(text))
    } catch (e: IllegalArgumentException) {
        ProntoResult.Error(e.message.orEmpty())
    }
}

// ── 能不能发 ──

/** 发不出去的原因。 */
sealed interface SendBlock {
    data object NoEmitter : SendBlock
    data object NoRanges : SendBlock
    data class CarrierOutOfRange(val carrierHz: Int) : SendBlock
    data class Invalid(val problems: List<String>) : SendBlock
}

/** 准备发的波形：可能为了落进发射头公布的频点，把载波挪到最近的频点（[snappedFromHz] 是原来的）。 */
data class SendPlan(val pattern: IrPattern, val snappedFromHz: Int? = null)

/**
 * 载波允许的偏差。Pronto 学习码的载波按 0.241 µs 的时基量化，38 kHz 会变成 38.03 kHz；
 * 有些机型只公布 30、33、36、38、40、56 kHz 这几个单独的频点，差一点也会被系统拒绝。
 * 接收头的带通一般有 ±5% 以上，挪 2% 以内不影响接收。
 */
const val CARRIER_SNAP_TOLERANCE = 0.02

/** 频段里离 [hz] 最近的频率；超出 [tolerance] 时返回 null。 */
fun snapCarrier(hz: Int, ranges: List<IntRange>, tolerance: Double = CARRIER_SNAP_TOLERANCE): Int? {
    if (ranges.any { hz in it }) return hz
    val nearest = ranges.map { hz.coerceIn(it.first, it.last) }.minByOrNull { abs(it - hz) } ?: return null
    return if (abs(nearest - hz) <= hz * tolerance) nearest else null
}

/** 判断一个波形能不能在本机发：先看有没有发射头、波形本身有没有问题，再看载波在不在频段里。 */
fun planSend(pattern: IrPattern, hasEmitter: Boolean, ranges: List<IntRange>): Pair<SendPlan?, SendBlock?> {
    if (!hasEmitter) return null to SendBlock.NoEmitter
    val problems = pattern.validate()
    if (problems.isNotEmpty()) return null to SendBlock.Invalid(problems)
    if (ranges.isEmpty()) return null to SendBlock.NoRanges
    val snapped = snapCarrier(pattern.carrierHz, ranges) ?: return null to SendBlock.CarrierOutOfRange(pattern.carrierHz)
    return if (snapped == pattern.carrierHz) {
        SendPlan(pattern) to null
    } else {
        SendPlan(pattern.copy(carrierHz = snapped), snappedFromHz = pattern.carrierHz) to null
    }
}

// ── 格式化 ──

/** 「38 kHz」「38.03 kHz」（数和单位之间是不换行空格）：整千赫不带小数，否则两位小数（Pronto 量化后的载波）。 */
fun formatCarrier(hz: Int): String = "${formatKhz(hz)}\u00A0kHz"

/** 发射头公布的频段：「30–57 kHz」，单独的频点写一个数，几段用顿号隔开。 */
fun formatRanges(ranges: List<IntRange>): String =
    ranges.sortedBy { it.first }.joinToString(tr("、", ", ")) { r ->
        if (r.first == r.last) formatCarrier(r.first) else "${formatKhz(r.first)}–${formatCarrier(r.last)}"
    }

/** 只要数、不带单位：「38」「38.03」。 */
internal fun formatKhz(hz: Int): String =
    if (hz % 1000 == 0) "${hz / 1000}" else fixed(hz / 1000.0, 2)

/** 总时长，毫秒一位小数：「67.5」。 */
fun formatMillis(micros: Long): String = fixed(micros / 1000.0, 1)

/** RC5、RC6 的翻转位：每发一次翻转。 */
fun IrProtocol.usesToggle(): Boolean = this == IrProtocol.RC5 || this == IrProtocol.RC6_MODE0

/** 载波的百分比偏差，界面上说明挪了多少：0.08 → 「0.1%」。 */
fun formatShiftPercent(fromHz: Int, toHz: Int): String =
    String.format(Locale.ROOT, "%.1f%%", abs(toHz - fromHz) * 100.0 / fromHz)

/** 预览、测试用：一个三星电视电源键的 Pronto 码（由编码器生成）。 */
fun samplePronto(): String = IrEncoder.encode(IrCode(IrProtocol.SAMSUNG32, 0x07, 0xe6)).toPronto()
