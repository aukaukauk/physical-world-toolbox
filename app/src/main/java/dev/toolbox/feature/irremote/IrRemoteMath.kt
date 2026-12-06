package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrKey
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.ir.IrRemoteProfile
import dev.toolbox.core.ir.parsePronto
import dev.toolbox.core.ir.toPronto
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
    return "0x${formatField(0, NumberBase.HEX, bits)}–0x${formatField(max, NumberBase.HEX, bits)}（0–$max）"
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

/**
 * 协议选项分三排：NEC 两种一排（「NEC 扩展」字多，两格才放得下一行），三星和 RC5 / RC6 一排，索尼三种一排。
 * 每种协议必须出现在某一排里（单元测试核对），以后加协议时要记得放进去。
 */
val PROTOCOL_ROWS: List<List<IrProtocol>> = listOf(
    listOf(IrProtocol.NEC, IrProtocol.NEC_EXTENDED),
    listOf(IrProtocol.SAMSUNG32, IrProtocol.RC5, IrProtocol.RC6_MODE0),
    listOf(IrProtocol.SONY12, IrProtocol.SONY15, IrProtocol.SONY20),
)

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

/** 亮的段数（红外灯点亮的次数）。 */
fun markCount(pattern: IrPattern): Int = (pattern.timingsMicros.size + 1) / 2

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
    ranges.sortedBy { it.first }.joinToString("、") { r ->
        if (r.first == r.last) formatCarrier(r.first) else "${formatKhz(r.first)}–${formatCarrier(r.last)}"
    }

/** 只要数、不带单位：「38」「38.03」。 */
internal fun formatKhz(hz: Int): String =
    if (hz % 1000 == 0) "${hz / 1000}" else String.format(Locale.ROOT, "%.2f", hz / 1000.0)

/** 总时长，毫秒一位小数：「67.5」。 */
fun formatMillis(micros: Long): String = String.format(Locale.ROOT, "%.1f", micros / 1000.0)

// ── 遥控器面板 ──

/** 面板上的一格：哪个键，以及当前键表里有没有它（没有就置灰）。 */
data class KeyCell(val key: IrKey, val available: Boolean)

/** 遥控器面板：上面 5 行 × 3 列的功能键（照设计稿的排法），下面的数字键（键表里一个数字都没有就不显示）。 */
data class RemoteLayout(val main: List<KeyCell>, val digits: List<KeyCell?>)

/** 功能键的排法，和设计稿一致：电源 静音 信号源 / 音量+ ↑ 频道+ / ← OK → / 音量− ↓ 频道− / 返回 主页 菜单。 */
val MAIN_KEYS: List<IrKey> = listOf(
    IrKey.POWER, IrKey.MUTE, IrKey.INPUT,
    IrKey.VOLUME_UP, IrKey.UP, IrKey.CHANNEL_UP,
    IrKey.LEFT, IrKey.OK, IrKey.RIGHT,
    IrKey.VOLUME_DOWN, IrKey.DOWN, IrKey.CHANNEL_DOWN,
    IrKey.BACK, IrKey.HOME, IrKey.MENU,
)

/** 数字键：1–9，最后一行中间是 0，两边空着。 */
val DIGIT_KEYS: List<IrKey?> = listOf(
    IrKey.DIGIT_1, IrKey.DIGIT_2, IrKey.DIGIT_3,
    IrKey.DIGIT_4, IrKey.DIGIT_5, IrKey.DIGIT_6,
    IrKey.DIGIT_7, IrKey.DIGIT_8, IrKey.DIGIT_9,
    null, IrKey.DIGIT_0, null,
)

fun remoteLayout(profile: IrRemoteProfile): RemoteLayout {
    val keys = profile.keys.keys
    val main = MAIN_KEYS.map { KeyCell(it, it in keys) }
    val hasDigits = DIGIT_KEYS.any { it != null && it in keys }
    val digits = if (hasDigits) DIGIT_KEYS.map { k -> k?.let { KeyCell(it, it in keys) } } else emptyList()
    return RemoteLayout(main, digits)
}

/** 一套键表用到的载波（去重、排序）。 */
fun profileCarriers(profile: IrRemoteProfile): List<Int> =
    profile.keys.values.mapNotNull { encodeOrNull(it)?.carrierHz }.distinct().sorted()

/** 协议族：同一族里几种位数（索尼 12 / 15 位）合成一个名字显示。 */
enum class ProtocolFamily { NEC, SAMSUNG, SIRC, RC5, RC6 }

fun IrProtocol.family(): ProtocolFamily = when (this) {
    IrProtocol.NEC, IrProtocol.NEC_EXTENDED -> ProtocolFamily.NEC
    IrProtocol.SAMSUNG32 -> ProtocolFamily.SAMSUNG
    IrProtocol.SONY12, IrProtocol.SONY15, IrProtocol.SONY20 -> ProtocolFamily.SIRC
    IrProtocol.RC5 -> ProtocolFamily.RC5
    IrProtocol.RC6_MODE0 -> ProtocolFamily.RC6
}

/** 一套键表的协议族；混了几族时取用得最多的。 */
fun profileFamily(profile: IrRemoteProfile): ProtocolFamily? =
    profile.keys.values.groupingBy { it.protocol.family() }.eachCount().maxByOrNull { it.value }?.key

/** NEC 系列长按发专用的短重复码，按下后马上接着发；其他协议长按重发整帧。 */
fun IrProtocol.hasDedicatedRepeat(): Boolean = this == IrProtocol.NEC || this == IrProtocol.NEC_EXTENDED

/** RC5、RC6 的翻转位：每次新按下翻转，同一次长按不变。 */
fun IrProtocol.usesToggle(): Boolean = this == IrProtocol.RC5 || this == IrProtocol.RC6_MODE0

/** 微秒向上取整成毫秒，排帧用。 */
internal fun ceilMillis(micros: Long): Long = (micros + 999) / 1000

/** 载波的百分比偏差，界面上说明挪了多少：0.08 → 「0.1%」。 */
fun formatShiftPercent(fromHz: Int, toHz: Int): String =
    String.format(Locale.ROOT, "%.1f%%", abs(toHz - fromHz) * 100.0 / fromHz)

/** 预览、示例用：三星键表里电源键的 Pronto 码（由编码器生成）。 */
fun samplePronto(): String = IrEncoder.encode(IrCode(IrProtocol.SAMSUNG32, 0x07, 0xe6)).toPronto()
