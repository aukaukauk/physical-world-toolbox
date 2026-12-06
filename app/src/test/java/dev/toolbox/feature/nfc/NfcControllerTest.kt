package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.Protection
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.Type2Chip
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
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
        val inspect: ((NfcTagSummary) -> ChipInspection?)? = null,
        val onTransit: () -> TransitResult? = { transit },
    ) : NfcTagHandle {
        val written = mutableListOf<List<NdefRecordData>>()
        var transitCalls = 0
        override fun summarize() = summary()
        override fun write(records: List<NdefRecordData>): NdefWriteResult {
            written += records
            return writeResult
        }
        override fun readBack() = back
        override fun readTransit(): TransitResult? {
            transitCalls++
            return onTransit()
        }
        override fun inspectChip(summary: NfcTagSummary) = inspect?.invoke(summary)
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

    @Test fun `chip check arrives after the summary is already shown`() = runTest {
        val c = controller()
        var seenDuringInspection: NfcUiState? = null
        val inspection = ChipInspection(
            chip = Type2Chip.NTAG213, signature = SignatureCheck.Mismatch, counters = listOf(3), counterDisabled = false,
            protection = Protection.Off, dump = null, felica = null,
        )
        c.onTag(
            FakeTag(
                inspect = { summary ->
                    assertEquals("NTAG215", summary.typeLabel)
                    seenDuringInspection = c.state.value
                    inspection
                },
            ),
        )
        testScheduler.advanceUntilIdle()
        val during = checkNotNull(seenDuringInspection)
        val first = during.read as ReadOutcome.Read
        assertNull(first.chip)
        assertEquals(NfcMode.READ, during.busy)
        val s = c.state.value
        val read = s.read as ReadOutcome.Read
        assertEquals(chipFacts(inspection), read.chip)
        assertEquals(first.facts, read.facts)
        assertNull(s.busy)
    }

    @Test fun `failing chip check keeps the summary and clears busy`() = runTest {
        val c = controller()
        c.onTag(FakeTag(inspect = { throw IllegalStateException("tag out of date") }))
        testScheduler.advanceUntilIdle()
        val read = c.state.value.read as ReadOutcome.Read
        assertNull(read.chip)
        assertEquals("NTAG215", read.facts.typeLabel)
        assertNull(c.state.value.busy)
        assertEquals(137, c.state.value.lastCapacity)
    }

    @Test fun `chip check with nothing to show leaves the read as it was`() = runTest {
        val c = controller()
        c.onTag(FakeTag(inspect = { ChipInspection(null, null, null, false, null, null, null) }))
        testScheduler.advanceUntilIdle()
        assertNull((c.state.value.read as ReadOutcome.Read).chip)
    }

    @Test fun `failed summary skips the chip check`() = runTest {
        val c = controller()
        var inspected = false
        c.onTag(FakeTag(summary = { throw IllegalStateException("tag out of date") }, inspect = { inspected = true; null }))
        testScheduler.advanceUntilIdle()
        assertEquals(ReadOutcome.Failed, c.state.value.read)
        assertFalse(inspected)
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
        // 射频技术合不合适由读卡那一层判断，页面逻辑不再自己看 IsoDep
        val noIsoDep = FakeTag(hasIsoDep = false, transit = TransitResult.NoSupportedTech)
        c.onTag(noIsoDep)
        testScheduler.advanceUntilIdle()
        assertEquals(TransitOutcome.NoTech, c.state.value.transit)
        assertEquals(1, noIsoDep.transitCalls)

        val gap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)
        val card = TransitCard(TransitScheme.T_UNION, "3100000000000000001", 2755, null, null, emptyList())
        val lost = TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST)
        val unread = listOf(
            TransitCard(TransitScheme.T_UNION, null, null, null, null, emptyList(), gaps = listOf(gap)),
            TransitCard(TransitScheme.SHENZHEN, null, null, null, null, emptyList(), gaps = listOf(lost)),
        )
        val cases = listOf(
            null to TransitOutcome.ConnectFailed,
            TransitResult.Success(listOf(card)) to TransitOutcome.Cards(listOf(card)),
            // 几个应用都没读成：每一张都带到页面上
            TransitResult.Unread(unread) to TransitOutcome.Unread(unread),
            TransitResult.NotTransitCard to TransitOutcome.NotTransit,
            TransitResult.NoSupportedTech to TransitOutcome.NoTech,
            TransitResult.Lost(TransitScheme.T_UNION) to TransitOutcome.Interrupted(TransitScheme.T_UNION),
            TransitResult.Lost(null) to TransitOutcome.Interrupted(null),
            TransitResult.Failed(TransitScheme.T_UNION, gap) to TransitOutcome.Failed(TransitScheme.T_UNION, gap),
            // 读卡器给的其余缺口只在几个应用一起列出时用，单独失败时页面只说关键那一步
            TransitResult.Failed(
                TransitScheme.JAPAN_IC,
                gap,
                otherGaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)),
            ) to TransitOutcome.Failed(TransitScheme.JAPAN_IC, gap),
        )
        for ((result, outcome) in cases) {
            c.onTag(FakeTag(hasIsoDep = true, transit = result))
            testScheduler.advanceUntilIdle()
            assertEquals(result.toString(), outcome, c.state.value.transit)
        }
    }

    @Test fun transitPhaseFollowsASequenceOfCards() = runTest {
        val c = controller()
        c.selectMode(NfcMode.TRANSIT)
        assertEquals(TransitPhase.WAITING, c.state.value.transitPhase())

        val card = TransitCard(TransitScheme.T_UNION, "3100000000000000001", 2755, null, null, emptyList())
        val first = FakeTag(hasIsoDep = true, transit = TransitResult.Success(listOf(card)))
        c.onTag(first)
        assertEquals(TransitPhase.READING, c.state.value.transitPhase())
        // 读取中再贴一张：忽略
        val ignored = FakeTag(hasIsoDep = true, transit = TransitResult.NotTransitCard)
        c.onTag(ignored)
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.CARD, c.state.value.transitPhase())
        assertEquals(1, first.transitCalls)
        assertEquals(0, ignored.transitCalls)

        val partial = card.copy(gaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 2)))
        c.onTag(FakeTag(hasIsoDep = true, transit = TransitResult.Success(listOf(partial))))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.CARD_PARTIAL, c.state.value.transitPhase())

        c.onTag(FakeTag(hasIsoDep = true, transit = TransitResult.Lost(TransitScheme.T_UNION)))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.INTERRUPTED, c.state.value.transitPhase())

        c.onTag(FakeTag(hasIsoDep = true, transit = TransitResult.NotTransitCard))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.NOT_TRANSIT, c.state.value.transitPhase())

        // 暂停不清掉已有的结果
        c.toggleListening()
        assertEquals(TransitPhase.NOT_TRANSIT, c.state.value.transitPhase())

        c.onTag(FakeTag(hasIsoDep = true, onTransit = { throw IllegalStateException("tag out of date") }))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.NO_CONNECTION, c.state.value.transitPhase())
        assertNull(c.state.value.busy)
    }

    @Test fun readerIsWantedInWriteTabAndWhenListening() = runTest {
        val c = controller()
        assertTrue(c.state.value.readerWanted)
        c.toggleListening()
        assertFalse(c.state.value.readerWanted)
        c.selectMode(NfcMode.WRITE)
        assertTrue(c.state.value.readerWanted)
    }

    @Test fun onlyTheTransitTabSkipsTheNdefCheck() = runTest {
        val c = controller()
        assertFalse(c.state.value.skipsNdefCheck)
        c.selectMode(NfcMode.TRANSIT)
        assertTrue(c.state.value.skipsNdefCheck)
        // 暂停、再开都不影响这一项，只看页签
        c.toggleListening()
        assertTrue(c.state.value.skipsNdefCheck)
        c.selectMode(NfcMode.WRITE)
        assertFalse(c.state.value.skipsNdefCheck)
        c.selectMode(NfcMode.READ)
        assertFalse(c.state.value.skipsNdefCheck)
    }

    @Test fun tagWithoutIsoDepStillReachesTheTransitReader() = runTest {
        val c = controller()
        c.selectMode(NfcMode.TRANSIT)
        val tag = FakeTag(hasIsoDep = false, transit = TransitResult.NoSupportedTech)
        c.onTag(tag)
        assertEquals(TransitPhase.READING, c.state.value.transitPhase())
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.NO_TECH, c.state.value.transitPhase())
        assertEquals(1, tag.transitCalls)
        assertNull(c.state.value.busy)

        // 连不上（null）是另一种结果
        c.onTag(FakeTag(hasIsoDep = true, transit = null))
        testScheduler.advanceUntilIdle()
        assertEquals(TransitPhase.NO_CONNECTION, c.state.value.transitPhase())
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
