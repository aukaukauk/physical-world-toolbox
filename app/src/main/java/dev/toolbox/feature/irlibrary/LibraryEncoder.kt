package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.feature.irremote.encodeOrNull
import dev.toolbox.feature.irremote.usesToggle
import java.util.Locale

// 码库里的协议怎么发。现有编码器（IrEncoder）认的直接交给它；其余几种是脉冲间隔编码，在这里按时序表现编。
//
// 时序和位布局的出处（只取事实）：NEC、三星沿用 IrEncoder 的时序，NECext 因此能和它的 NEC_EXTENDED 逐段对上；
// Kaseikyo、RCA、Pioneer 的时序和各协议的位布局取自 Flipper 固件 lib/infrared/encoder_decoder/ 下的协议定义
// （https://github.com/flipperdevices/flipperzero-firmware），数据一律从最低位发起；
// IRDB 的 D、S、F 怎么排成位取自 IrpTransmogrifier 的协议库
// （https://github.com/bengtmartensson/IrpTransmogrifier/blob/master/src/main/resources/IrpProtocols.xml）。

/**
 * 一组脉冲间隔编码的时序（微秒）。每帧 = 头（亮、灭）+ 每位（[bitMark] 亮，1 灭 [oneSpace]、0 灭 [zeroSpace]）
 * + 收尾的 [bitMark] 亮 + 灭到 [periodMicros]。帧长固定，所以尾段 = 周期 − 前面各段之和。
 *
 * Kaseikyo 标称载波约 37 kHz，这里用 38 kHz：差 2.7% 在接收头通带内，又能落在只公布 36 / 38 / 40 kHz 单点的手机上。
 * RCA 标称 56 kHz，照实写；手机发不了就按「载波不在本机频段」置灰。
 *
 * @property frames 点一下发几帧，首尾相接（Pioneer 发两帧）。
 */
enum class PdSpec(
    val carrierHz: Int,
    val headerMark: Int,
    val headerSpace: Int,
    val bitMark: Int,
    val oneSpace: Int,
    val zeroSpace: Int,
    val periodMicros: Int,
    val frames: Int,
) {
    NEC(38_000, 8_960, 4_480, 560, 1_680, 560, 110_000, 1),
    SAMSUNG(38_000, 4_480, 4_480, 560, 1_680, 560, 110_000, 1),
    KASEIKYO(38_000, 3_456, 1_728, 432, 1_296, 432, 130_000, 1),
    RCA(56_000, 4_000, 4_000, 500, 2_000, 1_000, 64_500, 1),
    PIONEER(40_000, 8_500, 4_225, 500, 1_500, 500, 87_225, 2),
}

/**
 * 按 [spec] 把 [data] 的低 [bits] 位从最低位起编成波形。帧放不下（尾段不大于 0）时返回 null。
 */
fun pulseDistance(spec: PdSpec, data: Long, bits: Int): IrPattern? {
    val frame = ArrayList<Int>(2 * bits + 4)
    frame += spec.headerMark
    frame += spec.headerSpace
    for (bit in 0 until bits) {
        frame += spec.bitMark
        frame += if (((data ushr bit) and 1L) == 1L) spec.oneSpace else spec.zeroSpace
    }
    frame += spec.bitMark
    val tail = spec.periodMicros - frame.sum()
    if (tail <= 0) return null
    frame += tail
    val timings = IntArray(frame.size * spec.frames) { frame[it % frame.size] }
    return IrPattern(spec.carrierHz, timings)
}

/** 一个信号的发法。 */
sealed interface WireCode {
    /** 交给现有的编码器。 */
    data class Builtin(val code: IrCode) : WireCode

    /** 这里的脉冲间隔编码。 */
    data class Pd(val spec: PdSpec, val data: Long, val bits: Int) : WireCode
}

/** 查发法的结果：能发，或者为什么不能。[label] 是文件里写的协议名，原样显示。 */
sealed interface WireLookup {
    data class Ok(val wire: WireCode) : WireLookup
    data class UnknownProtocol(val label: String) : WireLookup
    data class OutOfRange(val label: String) : WireLookup
}

private fun mask(bits: Int): Long = (1L shl bits) - 1

/** 六个字节从低位起排成 48 位。 */
private fun bytesLe(vararg bytes: Int): Long =
    bytes.foldIndexed(0L) { i, acc, b -> acc or ((b.toLong() and 0xFF) shl (8 * i)) }

/**
 * Flipper .ir 的已解析信号。地址、命令按协议位数掩码（和 Flipper 一样不报越界）。
 */
fun flipperWire(protocol: String, address: Long, command: Long): WireLookup {
    val a = address
    val c = command
    fun builtin(p: IrProtocol, addr: Long, cmd: Long) = WireLookup.Ok(WireCode.Builtin(IrCode(p, addr.toInt(), cmd.toInt())))
    fun pd(spec: PdSpec, data: Long, bits: Int) = WireLookup.Ok(WireCode.Pd(spec, data, bits))
    return when (protocol.lowercase(Locale.ROOT)) {
        "nec" -> builtin(IrProtocol.NEC, a and 0xFF, c and 0xFF)
        "samsung32" -> builtin(IrProtocol.SAMSUNG32, a and 0xFF, c and 0xFF)
        "rc6" -> builtin(IrProtocol.RC6_MODE0, a and 0xFF, c and 0xFF)
        "sirc" -> builtin(IrProtocol.SONY12, a and 0x1F, c and 0x7F)
        "sirc15" -> builtin(IrProtocol.SONY15, a and 0xFF, c and 0x7F)
        "sirc20" -> builtin(IrProtocol.SONY20, a and 0x1FFF, c and 0x7F)
        "rc5" -> builtin(IrProtocol.RC5, a and 0x1F, c and 0x3F)
        // Flipper 的 RC5X 只存命令的低 6 位，扩展的第 7 位恒为 1
        "rc5x" -> builtin(IrProtocol.RC5, a and 0x1F, 0x40L or (c and 0x3F))
        // NECext 的命令是 16 位，高字节不一定是低字节的反码，不能用 IrEncoder 的 NEC_EXTENDED
        "necext" -> pd(PdSpec.NEC, (a and 0xFFFF) or ((c and 0xFFFF) shl 16), 32)
        "nec42" -> pd(
            PdSpec.NEC,
            (a and mask(13)) or ((a.inv() and mask(13)) shl 13) or ((c and 0xFF) shl 26) or ((c.inv() and 0xFF) shl 34),
            42,
        )
        "nec42ext" -> pd(PdSpec.NEC, (a and mask(26)) or ((c and 0xFFFF) shl 26), 42)
        "kaseikyo" -> pd(PdSpec.KASEIKYO, kaseikyoData(a, c), 48)
        "rca" -> pd(
            PdSpec.RCA,
            (a and 0xF) or ((c and 0xFF) shl 4) or ((a.inv() and 0xF) shl 12) or ((c.inv() and 0xFF) shl 16),
            24,
        )
        "pioneer" -> pd(
            PdSpec.PIONEER,
            (a and 0xFF) or ((a.inv() and 0xFF) shl 8) or ((c and 0xFF) shl 16) or ((c.inv() and 0xFF) shl 24),
            32,
        )
        else -> WireLookup.UnknownProtocol(protocol)
    }
}

/**
 * Flipper 的 Kaseikyo 地址里放着厂商码（第 8–23 位）、设备（低 4 位）、子设备（第 4–7 位）和两位 ID（第 24–25 位）。
 * 第三个字节的低 4 位是厂商码两个字节异或后两半再异或的校验，最后一个字节是前三个数据字节的异或。
 */
private fun kaseikyoData(a: Long, c: Long): Long {
    val vendor = ((a shr 8) and 0xFFFF).toInt()
    val b0 = vendor and 0xFF
    val b1 = vendor shr 8
    val p = b0 xor b1
    val b2 = ((p and 0xF) xor (p shr 4)) or ((((a shr 4) and 0xF).toInt()) shl 4)
    val b3 = (a and 0xF).toInt() or (((c and 0xF).toInt()) shl 4)
    val b4 = ((((a shr 24) and 3).toInt() shl 6) or ((c shr 4) and 0x3F).toInt()) and 0xFF
    val b5 = b2 xor b3 xor b4
    return bytesLe(b0, b1, b2, b3, b4, b5)
}

/**
 * IRDB 码表的一行。D、S、F 超出协议的范围时是 [WireLookup.OutOfRange]。S 为负表示没有子设备号。
 */
fun irdbWire(protocol: String, device: Int, subdevice: Int, function: Int): WireLookup {
    val d = device
    val s = subdevice
    val f = function
    val outOfRange = WireLookup.OutOfRange(protocol)
    fun inRange(dMax: Int, sMax: Int, fMax: Int) = d in 0..dMax && s in -1..sMax && f in 0..fMax
    fun builtin(p: IrProtocol, addr: Int, cmd: Int) = WireLookup.Ok(WireCode.Builtin(IrCode(p, addr, cmd)))
    return when (protocol.lowercase(Locale.ROOT)) {
        "nec", "nec1", "nec2" -> {
            if (!inRange(255, 255, 255)) return outOfRange
            val sub = if (s < 0) 255 - d else s
            if (sub == 255 - d) builtin(IrProtocol.NEC, d, f) else builtin(IrProtocol.NEC_EXTENDED, d or (sub shl 8), f)
        }
        "necx1", "necx2" -> {
            if (!inRange(255, 255, 255)) return outOfRange
            val sub = if (s < 0) 255 - d else s
            if (sub == d) {
                builtin(IrProtocol.SAMSUNG32, d, f)
            } else {
                val data = d.toLong() or (sub.toLong() shl 8) or (f.toLong() shl 16) or ((f.inv() and 0xFF).toLong() shl 24)
                WireLookup.Ok(WireCode.Pd(PdSpec.SAMSUNG, data, 32))
            }
        }
        "sony12" -> if (inRange(31, 255, 127)) builtin(IrProtocol.SONY12, d, f) else outOfRange
        "sony15" -> if (inRange(255, 255, 127)) builtin(IrProtocol.SONY15, d, f) else outOfRange
        "sony20" -> if (inRange(31, 255, 127)) builtin(IrProtocol.SONY20, d or (maxOf(s, 0) shl 5), f) else outOfRange
        "rc5" -> if (inRange(31, 255, 127)) builtin(IrProtocol.RC5, d, f) else outOfRange
        "rc6" -> if (inRange(255, 255, 255)) builtin(IrProtocol.RC6_MODE0, d, f) else outOfRange
        "panasonic" -> {
            if (!inRange(255, 255, 255)) return outOfRange
            val sub = maxOf(s, 0)
            WireLookup.Ok(WireCode.Pd(PdSpec.KASEIKYO, bytesLe(0x02, 0x20, d, sub, f, d xor sub xor f), 48))
        }
        else -> WireLookup.UnknownProtocol(protocol)
    }
}

/** 一个信号的发法；原始码不需要发法，返回 null。 */
fun SignalBody.wire(): WireLookup? = when (this) {
    is SignalBody.Parsed -> flipperWire(protocol, address, command)
    is SignalBody.Irdb -> irdbWire(protocol, device, subdevice, function)
    is SignalBody.Raw -> null
}

/** 按发法编出波形。[toggle] 是 RC5 / RC6 的翻转位。编不出来时返回 null。 */
fun pattern(wire: WireCode, toggle: Boolean = false): IrPattern? = when (wire) {
    is WireCode.Builtin -> encodeOrNull(wire.code, toggle)
    is WireCode.Pd -> pulseDistance(wire.spec, wire.data, wire.bits)
}

/** 这个发法要不要每次翻转翻转位（RC5、RC6）。 */
fun WireCode.usesToggle(): Boolean = this is WireCode.Builtin && code.protocol.usesToggle()
