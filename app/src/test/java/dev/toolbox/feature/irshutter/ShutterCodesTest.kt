package dev.toolbox.feature.irshutter

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutterCodesTest {

    @Test
    fun `every command of every brand has a valid pattern`() {
        CameraBrand.entries.forEach { brand ->
            val commands = ShutterCodes.commands(brand)
            assertEquals(ShutterCommand.SHUTTER, commands.first())
            commands.forEach { command ->
                val pattern = ShutterCodes.pattern(brand, command)
                assertTrue("$brand $command: ${pattern.validate()}", pattern.validate().isEmpty())
            }
        }
    }

    @Test
    fun `each brand offers the commands its remote has`() {
        assertEquals(3, ShutterCodes.commands(CameraBrand.SONY).size)
        assertEquals(2, ShutterCodes.commands(CameraBrand.CANON).size)
        assertEquals(listOf(ShutterCommand.SHUTTER), ShutterCodes.commands(CameraBrand.NIKON))
        assertEquals(listOf(ShutterCommand.SHUTTER), ShutterCodes.commands(CameraBrand.PENTAX))
        assertEquals(listOf(ShutterCommand.SHUTTER), ShutterCodes.commands(CameraBrand.OLYMPUS))
    }

    @Test
    fun `a command the brand does not have is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ShutterCodes.pattern(CameraBrand.NIKON, ShutterCommand.VIDEO)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShutterCodes.pattern(CameraBrand.CANON, ShutterCommand.VIDEO)
        }
    }

    @Test
    fun `sony codes are SIRC20 address 0x1E3A at 40 kHz, three frames`() {
        val expected = mapOf(ShutterCommand.SHUTTER to 0x2D, ShutterCommand.DELAY_2S to 0x37, ShutterCommand.VIDEO to 0x48)
        expected.forEach { (command, cmd) ->
            val pattern = ShutterCodes.pattern(CameraBrand.SONY, command)
            assertEquals(IrEncoder.encode(IrCode(IrProtocol.SONY20, 0x1E3A, cmd)), pattern)
            assertEquals(40_000, pattern.carrierHz)
            assertEquals(135_000L, pattern.totalMicros)
        }
    }

    @Test
    fun `canon codes are two short bursts told apart by the gap`() {
        val shutter = ShutterCodes.pattern(CameraBrand.CANON, ShutterCommand.SHUTTER)
        val delayed = ShutterCodes.pattern(CameraBrand.CANON, ShutterCommand.DELAY_2S)
        assertArrayEquals(intArrayOf(489, 7_330, 489), shutter.timingsMicros)
        assertArrayEquals(intArrayOf(489, 5_360, 489), delayed.timingsMicros)
        assertEquals(32_700, shutter.carrierHz)
        assertEquals(32_700, delayed.carrierHz)
    }

    @Test
    fun `nikon code is the same burst sent twice`() {
        val pattern = ShutterCodes.pattern(CameraBrand.NIKON, ShutterCommand.SHUTTER)
        val t = pattern.timingsMicros
        assertEquals(15, t.size)
        assertEquals(135_580L, pattern.totalMicros)
        assertArrayEquals(t.copyOfRange(0, 7), t.copyOfRange(8, 15))
        assertArrayEquals(intArrayOf(2_000, 27_830, 390, 1_580, 410, 3_580, 400), t.copyOfRange(0, 7))
        assertEquals(63_200, t[7])
        assertEquals(38_400, pattern.carrierHz)
    }

    @Test
    fun `pentax code is one long mark then seven 1 ms marks`() {
        val pattern = ShutterCodes.pattern(CameraBrand.PENTAX, ShutterCommand.SHUTTER)
        val t = pattern.timingsMicros
        assertEquals(15, t.size)
        assertEquals(29_000L, pattern.totalMicros)
        assertEquals(13_000, t[0])
        assertEquals(3_000, t[1])
        assertEquals(8, t.indices.count { it % 2 == 0 })
        assertTrue(t.drop(2).all { it == 1_000 })
        assertEquals(38_000, pattern.carrierHz)
    }

    @Test
    fun `olympus code is NEC extended address 0x3B86 command 0x01`() {
        val pattern = ShutterCodes.pattern(CameraBrand.OLYMPUS, ShutterCommand.SHUTTER)
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.NEC_EXTENDED, 0x3B86, 0x01)), pattern)
        assertEquals(38_000, pattern.carrierHz)
    }

    @Test
    fun `each call returns a fresh array`() {
        val a = ShutterCodes.pattern(CameraBrand.NIKON, ShutterCommand.SHUTTER)
        a.timingsMicros[0] = 1
        assertEquals(2_000, ShutterCodes.pattern(CameraBrand.NIKON, ShutterCommand.SHUTTER).timingsMicros[0])
    }
}
