package dev.toolbox.core.ir

import dev.toolbox.core.tr

enum class IrProtocol { NEC, NEC_EXTENDED, SAMSUNG32, SONY12, SONY15, SONY20, RC5, RC6_MODE0 }

/**
 * 逻辑地址与命令均按通常书写方向传入。扩展 NEC 地址低字节先发；Samsung32 地址为重复两次的八位地址。
 * Sony20 的地址低五位是设备号，高八位是子设备号。RC5 命令支持扩展的第七位。
 */
data class IrCode(val protocol: IrProtocol, val address: Int, val command: Int)

/**
 * NEC、Samsung32 采用 Arduino-IRremote 的 [NEC](https://github.com/Arduino-IRremote/Arduino-IRremote/blob/master/src/ir_NEC.hpp)
 * 和 [Samsung](https://github.com/Arduino-IRremote/Arduino-IRremote/blob/master/src/ir_Samsung.hpp) 标称时序。
 * 38 kHz，基本单位 560 µs，两种协议的帧起点相隔 110 ms。Samsung32 使用完整帧重复。
 *
 * [Sony SIRC](https://github.com/Arduino-IRremote/Arduino-IRremote/blob/master/src/ir_Sony.hpp)
 * 为 40 kHz、600 µs 单位，命令在地址之前。一次按键发三帧，帧起点相隔 45 ms。
 *
 * [HarcToolbox 协议库](https://github.com/bengtmartensson/IrpTransmogrifier/blob/master/src/main/resources/IrpProtocols.xml)
 * 的 RC5 和 RC6 条目给出曼彻斯特极性、半位长度及帧周期。RC5 从起始位的首个亮半位开始计时；
 * RC6 模式 0 的翻转位宽度为普通位的两倍。翻转值由调用方在新按键时切换，长按期间保持。
 */
object IrEncoder {
    fun encode(code: IrCode, toggle: Boolean = false): IrPattern {
        checkFields(code)
        return when (code.protocol) {
            IrProtocol.NEC, IrProtocol.NEC_EXTENDED, IrProtocol.SAMSUNG32 -> pulseDistance(code)
            IrProtocol.SONY12, IrProtocol.SONY15, IrProtocol.SONY20 -> sony(code)
            IrProtocol.RC5 -> rc5(code, toggle)
            IrProtocol.RC6_MODE0 -> rc6(code, toggle)
        }
    }

    /** NEC 系列长按使用专用重复码，其他协议按同一翻转值重发。每次返回值均包含尾部静默。 */
    fun repeat(code: IrCode, toggle: Boolean = false): IrPattern {
        if (code.protocol != IrProtocol.NEC && code.protocol != IrProtocol.NEC_EXTENDED) return encode(code, toggle)
        checkFields(code)
        return IrPattern(38_000, intArrayOf(8_960, 2_240, 560, 98_240))
    }

    private fun checkFields(code: IrCode) {
        val addressBits = when (code.protocol) {
            IrProtocol.NEC_EXTENDED -> 16
            IrProtocol.SONY20 -> 13
            IrProtocol.SONY12, IrProtocol.RC5 -> 5
            else -> 8
        }
        val commandBits = when (code.protocol) {
            IrProtocol.SONY12, IrProtocol.SONY15, IrProtocol.SONY20, IrProtocol.RC5 -> 7
            else -> 8
        }
        require(code.address in 0 until (1 shl addressBits)) { tr("地址超出协议的 ${addressBits} 位范围", "address exceeds the protocol’s $addressBits bits") }
        require(code.command in 0 until (1 shl commandBits)) { tr("命令超出协议的 ${commandBits} 位范围", "command exceeds the protocol’s $commandBits bits") }
    }

    private fun pulseDistance(code: IrCode): IrPattern {
        val frame = Wave()
        frame.mark(if (code.protocol == IrProtocol.SAMSUNG32) 4_480 else 8_960)
        frame.space(4_480)
        val secondAddress = when (code.protocol) {
            IrProtocol.NEC_EXTENDED -> code.address ushr 8
            IrProtocol.SAMSUNG32 -> code.address
            else -> code.address.inv()
        }
        for (octet in intArrayOf(code.address, secondAddress, code.command, code.command.inv())) {
            for (bit in 0 until 8) {
                frame.mark(560)
                frame.space(if (octet and (1 shl bit) != 0) 1_680 else 560)
            }
        }
        frame.mark(560)
        return frame.finish(38_000, 110_000)
    }

    private fun sony(code: IrCode): IrPattern {
        val bits = when (code.protocol) {
            IrProtocol.SONY12 -> 12
            IrProtocol.SONY15 -> 15
            else -> 20
        }
        val frame = Wave()
        frame.mark(2_400)
        frame.space(600)
        val data = code.command or (code.address shl 7)
        for (bit in 0 until bits) {
            frame.mark(if (data and (1 shl bit) != 0) 1_200 else 600)
            frame.space(600)
        }
        val single = frame.finish(40_000, 45_000).timingsMicros
        return IrPattern(40_000, single + single + single)
    }

    private fun rc5(code: IrCode, toggle: Boolean): IrPattern {
        val frame = Wave()
        // 起始位的前半位为静默，发射从其后半位开始。字段位是命令第七位的反码。
        frame.mark(889)
        frame.manchester(code.command < 64, 889, markFirstForOne = false)
        frame.manchester(toggle, 889, markFirstForOne = false)
        val data = (code.address shl 6) or (code.command and 0x3f)
        for (bit in 10 downTo 0) frame.manchester(data and (1 shl bit) != 0, 889, markFirstForOne = false)
        return frame.finish(36_000, 114_000)
    }

    private fun rc6(code: IrCode, toggle: Boolean): IrPattern {
        val frame = Wave()
        frame.mark(2_664)
        frame.space(888)
        frame.manchester(true, 444, markFirstForOne = true)
        kotlin.repeat(3) { frame.manchester(false, 444, markFirstForOne = true) }
        frame.manchester(toggle, 888, markFirstForOne = true)
        val data = (code.address shl 8) or code.command
        for (bit in 15 downTo 0) frame.manchester(data and (1 shl bit) != 0, 444, markFirstForOne = true)
        return frame.finish(36_000, 107_000)
    }
}

/** 合并相邻的同电平半位，保证 Android 的数组始终从亮开始、亮灭交替。 */
private class Wave {
    private val durations = mutableListOf<Int>()

    fun mark(micros: Int) = append(true, micros)
    fun space(micros: Int) = append(false, micros)

    private fun append(mark: Boolean, micros: Int) {
        if ((durations.size % 2 == 0) == mark) durations.add(micros)
        else durations[durations.lastIndex] += micros
    }

    fun manchester(one: Boolean, halfBit: Int, markFirstForOne: Boolean) {
        val markFirst = one == markFirstForOne
        append(markFirst, halfBit)
        append(!markFirst, halfBit)
    }

    fun finish(frequency: Int, periodMicros: Int): IrPattern {
        space(periodMicros - durations.sum())
        return IrPattern(frequency, durations.toIntArray())
    }
}
