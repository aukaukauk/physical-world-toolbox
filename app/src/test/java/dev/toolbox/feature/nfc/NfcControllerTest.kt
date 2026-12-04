package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitResult
import dev.toolbox.core.nfc.transit.TransitScheme
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcControllerTest {
    private class FakeTag(
        override val hasIsoDep: Boolean = false,
        val summary: () -> NfcTagSummary = { tagSummary() },
        val writeResult: NdefWriteResult = NdefWriteResult.Written,
        val back: List<NdefRecordData>? = null,
        val transit: TransitResult? = TransitResult.NotTransitCard,
    ) : NfcTagHandle {
        val written = mutableListOf<List<NdefRecordData>>()
        override fun summarize() = summary()
        override fun write(records: List<NdefRecordData>): NdefWriteResult {
            written += records
            return writeResult
        }
        override fun readBack() = back
        override fun readTransit() = transit
    }

    private fun TestScope.controller() = NfcController(this, StandardTestDispatcher(testScheduler))

    @Test fun readStoresFactsAndRemembersCapacity() = runTest {
        val c = controller()
        c.onTag(FakeTag())
        assertEquals(NfcMode.READ, c.state.value.busy)
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertNull(s.busy)
        assertEquals("NTAG215", (s.read as ReadOutcome.Read).facts.typeLabel)
        assertEquals(137, s.lastCapacity)
    }

    @Test fun onlyOneTagIsHandledAtATime() = runTest {
        val c = controller()
        var calls = 0
        val tag = FakeTag(summary = { calls++; tagSummary() })
        c.onTag(tag)
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(1, calls)
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(2, calls)
    }

    @Test fun unexpectedFailureWhileReadingDoesNotCrash() = runTest {
        val c = controller()
        c.onTag(FakeTag(summary = { throw IllegalStateException("tag out of date") }))
        testScheduler.advanceUntilIdle()
        assertEquals(ReadOutcome.Failed, c.state.value.read)
        assertNull(c.state.value.busy)
    }

    @Test fun writeNeedsArmingAndUsesTheArmedContent() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        c.setWriteInput("hello")
        val tag = FakeTag(back = listOf(textRecord("hello")))
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertTrue(c.state.value.unarmedTap)
        assertTrue(tag.written.isEmpty())

        c.armWrite()
        assertTrue(c.state.value.writeArmed)
        assertFalse(c.state.value.unarmedTap)
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(listOf(textRecord("hello"))), tag.written)
        assertEquals(WriteOutcome(NdefWriteResult.Written, verified = true), c.state.value.write)
        assertFalse(c.state.value.writeArmed)

        // 写完一次就解除，再贴不会再写
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(1, tag.written.size)
    }

    @Test fun editingTheContentCancelsArming() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        c.setWriteInput("a")
        c.armWrite()
        c.setWriteInput("ab")
        assertFalse(c.state.value.writeArmed)
        val tag = FakeTag()
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertTrue(tag.written.isEmpty())
    }

    @Test fun emptyContentCannotBeArmed() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        c.armWrite()
        assertFalse(c.state.value.writeArmed)
        c.selectWriteKind(WriteKind.URI)
        c.setWriteInput("bad uri")
        assertEquals(WriteDraft.InvalidUri, c.state.value.draft)
        c.armWrite()
        assertFalse(c.state.value.writeArmed)
    }

    @Test fun writeResultsArePassedThroughAndUnverifiedWhenReadBackFails() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        c.setWriteInput("x")
        c.armWrite()
        c.onTag(FakeTag(writeResult = NdefWriteResult.TooLarge(needed = 50, capacity = 46)))
        testScheduler.advanceUntilIdle()
        assertEquals(WriteOutcome(NdefWriteResult.TooLarge(50, 46)), c.state.value.write)

        c.armWrite()
        c.onTag(FakeTag(back = null))
        testScheduler.advanceUntilIdle()
        assertEquals(WriteOutcome(NdefWriteResult.Written, verified = null), c.state.value.write)

        c.armWrite()
        c.onTag(FakeTag(back = listOf(textRecord("y"))))
        testScheduler.advanceUntilIdle()
        assertEquals(false, c.state.value.write?.verified)
    }

    @Test fun leavingWriteTabDisarms() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        c.setWriteInput("x")
        c.armWrite()
        c.selectMode(NfcMode.READ)
        assertFalse(c.state.value.writeArmed)
        c.selectMode(NfcMode.WRITE)
        val tag = FakeTag()
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertTrue(tag.written.isEmpty())
    }

    @Test fun transitOutcomes() = runTest {
        val c = controller()
        c.selectMode(NfcMode.TRANSIT)
        c.onTag(FakeTag(hasIsoDep = false))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitOutcome.NoIsoDep, c.state.value.transit)

        c.onTag(FakeTag(hasIsoDep = true, transit = TransitResult.NotTransitCard))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitOutcome.NotTransit, c.state.value.transit)

        c.onTag(FakeTag(hasIsoDep = true, transit = null))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitOutcome.ConnectFailed, c.state.value.transit)

        c.onTag(FakeTag(hasIsoDep = true, transit = TransitResult.Failed("读取钱包余额失败，状态字 6985")))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitOutcome.Failed("读取钱包余额失败，状态字 6985"), c.state.value.transit)

        val card = TransitCard(TransitScheme.T_UNION, "3100000000000000001", 2755, null, null, emptyList())
        c.onTag(FakeTag(hasIsoDep = true, transit = TransitResult.Success(card)))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitOutcome.Card(card), c.state.value.transit)
    }

    @Test fun readerIsWantedInWriteTabAndWhenListening() = runTest {
        val c = controller()
        assertTrue(c.state.value.readerWanted)
        c.toggleListening()
        assertFalse(c.state.value.readerWanted)
        c.selectMode(NfcMode.WRITE)
        assertTrue(c.state.value.readerWanted)
    }

    private companion object {
        fun tagSummary() = NfcTagSummary(
            uidHex = "04:01",
            techs = listOf("NfcA", "Ndef"),
            typeLabel = "NTAG215",
            atqaHex = "4400",
            sakHex = "00",
            maxTransceiveLength = null,
            mifareClassic = null,
            ultralight = null,
            ndef = NdefInfo("org.nfcforum.ndef.type2", 137, true, null, emptyList()),
        )
    }
}
