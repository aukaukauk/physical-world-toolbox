package dev.toolbox.core.ir

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 每条参考时长独立按线上字段与协议表展开；不以待测编码器或解码器生成期望值。 */
class IrEncoderTest {
    @Test
    fun vizioPower() {
        // Vizio 电源，Flipper-IRDB 的 UNIVERSAL_POWER_OFF_DEVICES.ir；线上字节 04 FB 08 F7，LSB 先发。
        val expected = intArrayOf(
            8960, 4480, 560, 560, 560, 560, 560, 1680, 560, 560, 560, 560,
            560, 560, 560, 560, 560, 560, 560, 1680, 560, 1680, 560, 560,
            560, 1680, 560, 1680, 560, 1680, 560, 1680, 560, 1680, 560, 560,
            560, 560, 560, 560, 560, 1680, 560, 560, 560, 560, 560, 560,
            560, 560, 560, 1680, 560, 1680, 560, 1680, 560, 560, 560, 1680,
            560, 1680, 560, 1680, 560, 1680, 560, 42240,
        )
        val code = IrCode(IrProtocol.NEC, 0x04, 0x08)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(38_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun tclPower() {
        // TCL 32S327 电源，Flipper-IRDB 的 TVs/TCL/TCL_32S327.ir，字节 EA C7 17 E8。
        val expected = intArrayOf(
            8960, 4480, 560, 560, 560, 1680, 560, 560, 560, 1680, 560, 560,
            560, 1680, 560, 1680, 560, 1680, 560, 1680, 560, 1680, 560, 1680,
            560, 560, 560, 560, 560, 560, 560, 1680, 560, 1680, 560, 1680,
            560, 1680, 560, 1680, 560, 560, 560, 1680, 560, 560, 560, 560,
            560, 560, 560, 560, 560, 560, 560, 560, 560, 1680, 560, 560,
            560, 1680, 560, 1680, 560, 1680, 560, 40000,
        )
        val code = IrCode(IrProtocol.NEC_EXTENDED, 0xc7ea, 0x17)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(38_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun samsungPower() {
        // 三星 BN59-01315B 电源，Flipper-IRDB 同名采集文件，字节 07 07 E6 19。
        val expected = intArrayOf(
            4480, 4480, 560, 1680, 560, 1680, 560, 1680, 560, 560, 560, 560,
            560, 560, 560, 560, 560, 560, 560, 1680, 560, 1680, 560, 1680,
            560, 560, 560, 560, 560, 560, 560, 560, 560, 560, 560, 560,
            560, 1680, 560, 1680, 560, 560, 560, 560, 560, 1680, 560, 1680,
            560, 1680, 560, 1680, 560, 560, 560, 560, 560, 1680, 560, 1680,
            560, 560, 560, 560, 560, 560, 560, 48960,
        )
        val code = IrCode(IrProtocol.SAMSUNG32, 0x07, 0xe6)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(38_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun sonyTvPower() {
        // 索尼 KDL-46W905A 采集文件电源键。IRP Sony12，命令 15、设备 01。
        val expected = intArrayOf(
            2400, 600, 1200, 600, 600, 600, 1200, 600, 600, 600, 1200, 600,
            600, 600, 600, 600, 1200, 600, 600, 600, 600, 600, 600, 600,
            600, 25800,
        )
        val code = IrCode(IrProtocol.SONY12, 0x01, 0x15)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(40_000, frame.carrierHz)
        assertArrayEquals(expected + expected + expected, frame.timingsMicros)
    }

    @Test
    fun sonyTvBack() {
        // 索尼 KDL-46W905A 采集文件返回键。IRP Sony15，命令 23、设备 97。
        val expected = intArrayOf(
            2400, 600, 1200, 600, 1200, 600, 600, 600, 600, 600, 600, 600,
            1200, 600, 600, 600, 1200, 600, 1200, 600, 1200, 600, 600, 600,
            1200, 600, 600, 600, 600, 600, 1200, 19800,
        )
        val code = IrCode(IrProtocol.SONY15, 0x97, 0x23)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(40_000, frame.carrierHz)
        assertArrayEquals(expected + expected + expected, frame.timingsMicros)
    }

    @Test
    fun sonyBluRayPower() {
        // Flipper-IRDB 采集记录 #495，BDP-N460 电源，设备 1A、子设备 E2，命令 15。
        val expected = intArrayOf(
            2400, 600, 1200, 600, 600, 600, 1200, 600, 600, 600, 1200, 600,
            600, 600, 600, 600, 600, 600, 1200, 600, 600, 600, 1200, 600,
            1200, 600, 600, 600, 1200, 600, 600, 600, 600, 600, 600, 600,
            1200, 600, 1200, 600, 1200, 12600,
        )
        val code = IrCode(IrProtocol.SONY20, 0x1c5a, 0x15)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(40_000, frame.carrierHz)
        assertArrayEquals(expected + expected + expected, frame.timingsMicros)
    }

    @Test
    fun rc5WithStandardField() {
        // Arduino-IRremote ir_RC5_RC6.hpp 的 RC5 采样 D=11、F=36，HarcToolbox RC5 时基。
        val expected = intArrayOf(
            889, 889, 1778, 1778, 1778, 889, 889, 889, 889, 1778, 889, 889,
            889, 889, 1778, 1778, 889, 889, 1778, 90886,
        )
        val code = IrCode(IrProtocol.RC5, 0x11, 0x36)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(36_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun rc5WithExtendedFieldAndToggle() {
        // 同一来源的扩展 RC5 样本 D=11、F=76、T=1，字段位为零。
        val expected = intArrayOf(
            1778, 1778, 889, 889, 1778, 889, 889, 889, 889, 1778, 889, 889,
            889, 889, 1778, 1778, 889, 889, 1778, 90886,
        )
        val code = IrCode(IrProtocol.RC5, 0x11, 0x76)
        val frame = IrEncoder.encode(code, toggle = true)
        assertEquals(36_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun rc6PowerFirstPress() {
        // Flipper-IRDB 的 UNIVERSAL_POWER_OFF_DEVICES.ir，飞利浦电源 00/0C。HarcToolbox RC6，T=0。
        val expected = intArrayOf(
            2664, 888, 444, 888, 444, 444, 444, 444, 444, 888, 888, 444,
            444, 444, 444, 444, 444, 444, 444, 444, 444, 444, 444, 444,
            444, 444, 444, 444, 444, 444, 444, 444, 444, 444, 888, 444,
            444, 888, 444, 444, 444, 83912,
        )
        val code = IrCode(IrProtocol.RC6_MODE0, 0x00, 0x0c)
        val frame = IrEncoder.encode(code, toggle = false)
        assertEquals(36_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun rc6PowerNextPress() {
        // 同一电源键的新一次按下，双宽翻转位 T=1，两边同电平相邻半位应合并。
        val expected = intArrayOf(
            2664, 888, 444, 888, 444, 444, 444, 444, 1332, 1332, 444, 444,
            444, 444, 444, 444, 444, 444, 444, 444, 444, 444, 444, 444,
            444, 444, 444, 444, 444, 444, 444, 444, 888, 444, 444, 888,
            444, 444, 444, 83912,
        )
        val code = IrCode(IrProtocol.RC6_MODE0, 0x00, 0x0c)
        val frame = IrEncoder.encode(code, toggle = true)
        assertEquals(36_000, frame.carrierHz)
        assertArrayEquals(expected, frame.timingsMicros)
    }

    @Test
    fun holdUsesTheShortNecRepeatAndReusesOtherProtocols() {
        for (protocol in IrProtocol.entries) {
            val code = IrCode(protocol, 1, 2)
            if (protocol in listOf(IrProtocol.NEC, IrProtocol.NEC_EXTENDED)) {
                assertEquals(IrPattern(38_000, intArrayOf(8960, 2240, 560, 98240)), IrEncoder.repeat(code))
            } else {
                assertEquals(IrEncoder.encode(code, toggle = true), IrEncoder.repeat(code, toggle = true))
            }
        }
    }

    @Test
    fun rejectsOutOfRangeFieldsForPressAndHold() {
        val maxAddress = listOf(255, 65535, 255, 31, 255, 8191, 31, 255)
        val maxCommand = listOf(255, 255, 255, 127, 127, 127, 127, 255)
        for (protocol in IrProtocol.entries) {
            val max = IrCode(protocol, maxAddress[protocol.ordinal], maxCommand[protocol.ordinal])
            assertEquals(emptyList<String>(), IrEncoder.encode(max).validate())
            val invalid = listOf(
                max.copy(address = -1), max.copy(address = max.address + 1),
                max.copy(command = -1), max.copy(command = max.command + 1),
            )
            for (code in invalid) {
                assertThrows(IllegalArgumentException::class.java) { IrEncoder.encode(code) }
                assertThrows(IllegalArgumentException::class.java) { IrEncoder.repeat(code) }
            }
        }
    }
}
