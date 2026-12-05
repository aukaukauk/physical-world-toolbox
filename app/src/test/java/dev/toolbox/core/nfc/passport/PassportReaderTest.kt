package dev.toolbox.core.nfc.passport

import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PassportReaderTest {
    private val key = bacKeyInput("L898902C3", "740812", "120415")
    private val random = ByteArray(24) { (it * 7 + 3).toByte() }
    private val today = LocalDate.of(2026, 12, 5)

    private val dg1 = DgTest.dg1Bytes(MrzTest.SAMPLE)
    private val sod = Der.tlv(0x77, ByteArray(300) { (it % 251).toByte() })
    private val dg2 = Der.tlv(0x75, ByteArray(20) + "FFD8FFE0".hexToByteArray() + ByteArray(576) { it.toByte() })
    private val files = mapOf(LdsFile.DG1 to dg1, LdsFile.SOD to sod, LdsFile.DG2 to dg2)

    private fun read(chip: FakePassport, progress: MutableList<PassportProgress> = mutableListOf()): PassportResult =
        PassportReader.read(chip, key, random, today) { progress += it }

    @Test fun `a whole passport reads through BAC and secure messaging`() {
        val progress = mutableListOf<PassportProgress>()
        val chip = FakePassport(key, files)
        val result = read(chip, progress) as PassportResult.Read
        assertNull(result.stoppedAt)
        assertEquals("ERIKSSON", result.data.dg1.fields!!.surname)
        assertArrayEquals(dg1, result.data.dg1Bytes)
        assertArrayEquals(sod, result.data.sod)
        assertArrayEquals(dg2, result.data.dg2)
        // 阶段按顺序出现，读完 DG1 以后每次都带上已读的部分
        assertEquals(PassportStage.entries.toList(), progress.map { it.stage }.distinct())
        assertTrue(progress.dropWhile { it.data == null }.all { it.data != null })
        val photo = progress.filter { it.stage == PassportStage.DG2 && it.total > 0 }
        assertEquals(dg2.size, photo.last().done)
        assertEquals(dg2.size, photo.last().total)
        // 先读 4 字节头，之后每块 224 字节
        val dg2Reads = chip.reads.filter { it.first == LdsFile.DG2 }
        assertEquals(Triple(LdsFile.DG2, 0, 4), dg2Reads.first())
        assertEquals(224, dg2Reads[1].third)
    }

    @Test fun `losing the passport during DG2 keeps text and SOD`() {
        val chip = FakePassport(key, files, onRead = FakePassport.dropAt(LdsFile.DG2, 4))
        val result = read(chip) as PassportResult.Read
        assertEquals(PassportStage.DG2, result.stoppedAt)
        assertEquals(PassportFailure.LOST, result.stopReason)
        assertNotNull(result.data.sod)
        assertNull(result.data.dg2)
        assertEquals("L898902C3", result.data.dg1.fields!!.number)
    }

    @Test fun `losing it before DG1 is done is a plain failure`() {
        val result = read(FakePassport(key, files, onRead = FakePassport.dropAt(LdsFile.DG1, 0)))
        assertEquals(PassportResult.Failed(PassportFailure.LOST, null, false), result)
    }

    @Test fun `no eMRTD applet is not a passport`() {
        val result = read(FakePassport(key, files, appletSw = 0x6A82))
        assertEquals(PassportResult.Failed(PassportFailure.NOT_PASSPORT, 0x6A82, false), result)
    }

    @Test fun `a wrong key is rejected and PACE support is reported`() {
        val chip = FakePassport(bacKeyInput("L898902C3", "740812", "120416"), files, cardAccess = true)
        val result = read(chip) as PassportResult.Failed
        assertEquals(PassportFailure.BAC_REJECTED, result.reason)
        assertEquals(0x6300, result.sw)
        assertTrue(result.paceAdvertised)
    }

    @Test fun `a chip that only takes short reads falls back to 128 byte blocks`() {
        val chip = FakePassport(key, files, maxLe = 0x80)
        val result = read(chip) as PassportResult.Read
        assertNull(result.stoppedAt)
        assertArrayEquals(dg2, result.data.dg2)
        assertTrue(chip.reads.filter { it.first == LdsFile.DG2 }.drop(1).all { it.third <= 0x80 })
    }

    @Test fun `a missing file stops with the chip's status word`() {
        val result = read(FakePassport(key, mapOf(LdsFile.DG1 to dg1, LdsFile.SOD to sod))) as PassportResult.Read
        assertEquals(PassportStage.DG2, result.stoppedAt)
        assertEquals(PassportFailure.REFUSED, result.stopReason)
        assertEquals(0x6A82, result.stopSw)
    }

    @Test fun `cancellation from the progress callback is not swallowed`() {
        try {
            PassportReader.read(FakePassport(key, files), key, random, today) { p ->
                if (p.stage == PassportStage.SOD) throw CancellationException("stop")
            }
            fail("取消应当抛出来")
        } catch (_: CancellationException) {
        }
    }
}
