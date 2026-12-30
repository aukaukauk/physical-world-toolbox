package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.PasswordResult
import dev.toolbox.core.nfc.Protection
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.Type2Chip
import dev.toolbox.core.nfc.emv.CardNetwork
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvProblem
import dev.toolbox.core.nfc.emv.EmvResult
import dev.toolbox.core.nfc.emv.EmvStep
import dev.toolbox.core.nfc.emv.LogStatus
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitResult
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.ui.haptics.HapticKind
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcControllerTest {
    private class FakeTag(
        override val uidHex: String = "04:01",
        override val hasIsoDep: Boolean = false,
        val summary: () -> NfcTagSummary = { tagSummary() },
        val writeResult: NdefWriteResult = NdefWriteResult.Written,
        val back: List<NdefRecordData>? = null,
        val transit: () -> TransitResult? = { TransitResult.NotTransitCard },
        val payment: () -> Boolean? = { false },
        val bank: () -> EmvResult? = { EmvResult.NotPaymentCard },
        val inspect: ((NfcTagSummary) -> ChipInspection?)? = null,
        val passwordResult: PasswordResult = PasswordResult.DONE,
    ) : NfcTagHandle {
        val written = mutableListOf<List<NdefRecordData>>()
        val calls = mutableListOf<String>()
        override fun summarize() = summary()
        override fun write(records: List<NdefRecordData>): NdefWriteResult {
            written += records
            return writeResult
        }
        override fun readBack() = back
        override fun readTransit(): TransitResult? {
            calls += "transit"
            return transit()
        }
        override fun inspectChip(summary: NfcTagSummary) = inspect?.invoke(summary)
        override fun hasPaymentApp(): Boolean? {
            calls += "payment"
            return payment()
        }
        override fun readBank(): EmvResult? {
            calls += "bank"
            return bank()
        }
        override fun erase(): NdefWriteResult {
            calls += "erase"
            return writeResult
        }
        override fun lock(): NdefWriteResult {
            calls += "lock"
            return writeResult
        }
        var password: ByteArray? = null
        override fun setPassword(password: ByteArray): PasswordResult {
            calls += "set"
            this.password = password
            return passwordResult
        }
        override fun clearPassword(password: ByteArray): PasswordResult {
            calls += "clear"
            this.password = password
            return passwordResult
        }
    }

    private fun TestScope.controller() = NfcController(this, StandardTestDispatcher(testScheduler))

    private fun TestScope.tap(c: NfcController, tag: FakeTag): NfcUiState {
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        return c.state.value
    }

    // ── 认卡 ──

    @Test fun `a tag is shown with its records and its capacity is remembered`() = runTest {
        val c = controller()
        assertTrue(c.state.value.waiting)
        c.onTag(FakeTag())
        assertEquals(NfcBusy.READING, c.state.value.busy)
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertNull(s.busy)
        val read = s.read as ReadOutcome.Tag
        assertEquals("NTAG215", read.facts.typeLabel)
        assertEquals(listOf(textRecord("hi")), read.records)
        assertEquals(137, s.lastCapacity)
        assertEquals(1, s.finished)
        assertNull(s.haptic)
        assertFalse(s.waiting)
    }

    @Test fun `a plain tag is never asked for transit or payment applications`() = runTest {
        val tag = FakeTag()
        tap(controller(), tag)
        assertEquals(emptyList<String>(), tag.calls)
        // CPU 卡上有写好的内容也直接当标签
        val withContent = FakeTag(hasIsoDep = true)
        tap(controller(), withContent)
        assertEquals(emptyList<String>(), withContent.calls)
    }

    @Test fun `a transit card is tried first and may also be a bank card`() = runTest {
        val c = controller()
        val card = TransitCard(TransitScheme.T_UNION, "3100000000000000001", 2755, null, null, emptyList())
        val tag = cpuCard(transit = { TransitResult.Success(listOf(card)) })
        assertEquals(ReadOutcome.Transit(TransitOutcome.Cards(listOf(card))), tap(c, tag).read)
        assertEquals(listOf("transit", "payment"), tag.calls)
        val both = tap(c, cpuCard(transit = { TransitResult.Success(listOf(card)) }, payment = { true })).read
        assertEquals(ReadOutcome.Transit(TransitOutcome.Cards(listOf(card)), payment = true), both)
        assertTrue(both.offersBankRead)
    }

    @Test fun `a FeliCa card goes to the transit reader but not to the payment check`() = runTest {
        val tag = FakeTag(summary = { tagSummary(techs = listOf("NfcF"), ndef = null) })
        assertTrue(tap(controller(), tag).read is ReadOutcome.Tag)
        assertEquals(listOf("transit"), tag.calls)
    }

    @Test fun `a transit card that was lifted or refused is still a transit card`() = runTest {
        val c = controller()
        val gap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)
        val lost = tap(c, cpuCard(transit = { TransitResult.Lost(null) }, payment = { true }))
        assertEquals(ReadOutcome.Transit(TransitOutcome.Interrupted(null)), lost.read)
        assertEquals(HapticKind.REJECT, lost.haptic)
        val failed = tap(c, cpuCard(transit = { TransitResult.Failed(TransitScheme.T_UNION, gap) }))
        assertEquals(ReadOutcome.Transit(TransitOutcome.Failed(TransitScheme.T_UNION, gap)), failed.read)
    }

    @Test fun `a card that refused the transit application is checked for payment before giving up`() = runTest {
        val c = controller()
        val gap = TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, sw = 0x6985)
        val refused = { TransitResult.Failed(TransitScheme.T_UNION, gap) }
        assertEquals(ReadOutcome.BankFound, tap(c, cpuCard(transit = refused, payment = { true })).read)
        assertEquals(ReadOutcome.Transit(TransitOutcome.Failed(TransitScheme.T_UNION, gap)), tap(c, cpuCard(transit = refused)).read)
    }

    @Test fun `a bank card is recognised but not read until asked`() = runTest {
        val c = controller()
        val tag = cpuCard(payment = { true })
        assertEquals(ReadOutcome.BankFound, tap(c, tag).read)
        assertFalse("bank" in tag.calls)
    }

    @Test fun `a CPU card that is neither is shown as a tag`() = runTest {
        val c = controller()
        assertTrue(tap(c, cpuCard()).read is ReadOutcome.Tag)
        // 断了、抛了异常都当成不是
        assertTrue(tap(c, cpuCard(transit = { throw IllegalStateException("tag out of date") }, payment = { null })).read is ReadOutcome.Tag)
    }

    @Test fun `failed summary shows a failure and skips everything else`() = runTest {
        val c = controller()
        var inspected = false
        val s = tap(c, FakeTag(summary = { throw IllegalStateException("tag out of date") }, inspect = { inspected = true; null }))
        assertEquals(ReadOutcome.Failed, s.read)
        assertNull(s.busy)
        assertEquals(HapticKind.REJECT, s.haptic)
        assertFalse(inspected)
    }

    @Test fun `only one tag is handled at a time`() = runTest {
        val c = controller()
        var calls = 0
        val tag = FakeTag(summary = { calls++; tagSummary() })
        c.onTag(tag)
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(1, calls)
        tap(c, tag)
        assertEquals(2, calls)
    }

    // ── 芯片体检 ──

    @Test fun `chip check arrives after the summary is already shown`() = runTest {
        val c = controller()
        var during: NfcUiState? = null
        val inspection = ChipInspection(
            chip = Type2Chip.NTAG213, signature = SignatureCheck.Mismatch, counters = listOf(3), counterDisabled = false,
            protection = Protection.Off, dump = null, felica = null,
        )
        val s = tap(c, FakeTag(inspect = { during = c.state.value; inspection }))
        val seen = checkNotNull(during)
        val first = seen.read as ReadOutcome.Tag
        assertNull(first.chip)
        assertEquals(NfcBusy.READING, seen.busy)
        assertEquals(first.copy(chip = chipFacts(inspection)), s.read)
        // 补上体检结果不算又处理了一张卡
        assertEquals(1, s.finished)
    }

    @Test fun `failing or empty chip check keeps the summary`() = runTest {
        val c = controller()
        assertNull((tap(c, FakeTag(inspect = { throw IllegalStateException("tag out of date") })).read as ReadOutcome.Tag).chip)
        assertNull((tap(c, FakeTag(inspect = { ChipInspection(null, null, null, false, null, null, null) })).read as ReadOutcome.Tag).chip)
        assertNull(c.state.value.busy)
    }

    // ── 银行卡 ──

    @Test fun `reading a bank card waits for the next tap and then ignores the same card`() = runTest {
        val c = controller()
        c.armBankRead()
        assertNull("还没认出银行卡", c.state.value.armed)
        val tag = cpuCard(payment = { true }, bank = { EmvResult.Card(bankCard) })
        tap(c, tag)
        val round = c.state.value.round
        c.armBankRead()
        assertEquals(TagJob.BANK, c.state.value.armed)
        assertEquals(round + 1, c.state.value.round)
        assertTrue(c.state.value.waiting)
        val s = tap(c, tag)
        assertEquals(ReadOutcome.Bank(BankCardOutcome.Read(bankCard)), s.read)
        assertNull(s.armed)
        // 读完不重开读卡模式，卡还贴着也不会再读一次
        assertEquals(round + 1, s.round)
        tap(c, tag)
        assertEquals(1, tag.calls.count { it == "bank" })
        assertEquals(s, c.state.value)
        // 换一张照常认
        assertTrue(tap(c, FakeTag(uidHex = "04:02")).read is ReadOutcome.Tag)
    }

    @Test fun `a bank card that was not read completely can be tapped again`() = runTest {
        val c = controller()
        val partial = bankCard.copy(problem = EmvProblem(EmvStep.RECORDS, null))
        val tag = cpuCard(payment = { true }, bank = { EmvResult.Card(partial) })
        tap(c, tag)
        c.armBankRead()
        tap(c, tag)
        assertEquals(ReadOutcome.BankFound, tap(c, tag).read)
    }

    @Test fun `bank outcomes`() = runTest {
        val c = controller()
        val problem = EmvProblem(EmvStep.SELECT, 0x6A82)
        val cases = listOf<Pair<() -> EmvResult?, BankCardOutcome>>(
            { null } to BankCardOutcome.ConnectFailed,
            { throw IllegalStateException("tag out of date") } to BankCardOutcome.ConnectFailed,
            { EmvResult.NotPaymentCard } to BankCardOutcome.NotPaymentCard,
            { EmvResult.Failed(problem) } to BankCardOutcome.Failed(problem),
        )
        for ((bank, outcome) in cases) {
            val tag = cpuCard(payment = { true }, bank = bank)
            tap(c, tag)
            c.armBankRead()
            val s = tap(c, tag)
            assertEquals(ReadOutcome.Bank(outcome), s.read)
            assertEquals(HapticKind.REJECT, s.haptic)
        }
        tap(c, cpuCard(payment = { true }))
        c.armBankRead()
        assertEquals(ReadOutcome.Bank(BankCardOutcome.NotCpuCard), tap(c, FakeTag()).read)
    }

    @Test fun `a confirmation opened for a previous read never arms an action on the replacement`() = runTest {
        val c = controller()
        val previous = tap(c, FakeTag()).finished
        val next = FakeTag(uidHex = "04:02", summary = { tagSummary().copy(uidHex = "04:02") })
        tap(c, next)
        for (operation in listOf(TagJob.ERASE, TagJob.LOCK, TagJob.COPY, TagJob.SET_PASSWORD, TagJob.CLEAR_PASSWORD)) {
            c.armManage("04:01", operation, expectedRead = previous)
            assertNull(c.state.value.armed)
        }
        tap(c, next)
        assertTrue(next.calls.isEmpty())
        c.armManage("04:02", TagJob.ERASE, expectedRead = c.state.value.finished)
        tap(c, next)
        assertEquals(listOf("erase"), next.calls)
    }

    @Test fun `writing to the source drops its obsolete content, including unverified and mismatching writes`() = runTest {
        val after = listOf(textRecord("after"))
        for (back in listOf(after, null, listOf(textRecord("other")))) {
            val c = controller()
            tap(c, FakeTag())
            c.selectMode(NfcMode.WRITE)
            c.armWrite(after)
            tap(c, FakeTag(back = back))
            c.selectMode(NfcMode.READ)
            assertNull(c.state.value.read)
            c.armManage("04:01", TagJob.COPY)
            assertNull(c.state.value.armed)
            assertTrue(c.state.value.waiting)
        }
    }

    @Test fun `writing another tag or rejecting a write keeps the original source`() = runTest {
        val after = listOf(textRecord("after"))
        for (target in listOf(FakeTag(uidHex = "04:02", back = after), FakeTag(writeResult = NdefWriteResult.ReadOnly))) {
            val c = controller()
            val old = tap(c, FakeTag()).read
            c.selectMode(NfcMode.WRITE)
            c.armWrite(after)
            tap(c, target)
            c.selectMode(NfcMode.READ)
            assertEquals(old, c.state.value.read)
        }
    }

    @Test fun `a callback overlapping the end of a copy cannot claim it again`() = runTest {
        val c = controller()
        tap(c, FakeTag())
        c.armManage("04:01", TagJob.COPY)
        val next = FakeTag(uidHex = "04:02")
        val late = FakeTag(uidHex = "04:03")
        val between = object : NfcTagHandle by late {
            override val uidHex: String get() {
                testScheduler.runCurrent()
                return late.uidHex
            }
        }
        c.onTag(next)
        c.onTag(between)
        testScheduler.advanceUntilIdle()
        assertEquals(1, next.written.size)
        assertTrue(late.written.isEmpty())
        assertNull(c.state.value.busy)
        assertNull(c.state.value.armed)
    }

    @Test fun `a result completed after leaving the write tab stays out of a new visit`() = runTest {
        val c = controller()
        val after = listOf(textRecord("after"))
        val tag = FakeTag(back = after)
        c.selectMode(NfcMode.WRITE)
        c.armWrite(after)
        c.onTag(tag)
        c.selectMode(NfcMode.READ)
        c.selectMode(NfcMode.WRITE)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(after), tag.written)
        assertEquals(1, c.state.value.finished)
        assertNull(c.state.value.done)
        assertNull(c.state.value.busy)
    }

    // ── 写入 ──

    @Test fun `a tag is written only after asking and only once`() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        val hello = listOf(textRecord("hello"))
        val tag = FakeTag(back = hello)
        tap(c, tag)
        assertTrue(tag.written.isEmpty())
        assertEquals(0, c.state.value.finished)

        c.armWrite(hello)
        c.onTag(tag)
        assertEquals(NfcBusy.WRITING, c.state.value.busy)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(hello), tag.written)
        assertEquals(JobOutcome(TagJob.WRITE), c.state.value.done)
        assertEquals(HapticKind.CONFIRM, c.state.value.haptic)
        assertNull(c.state.value.armed)

        // 写完一次就解除，再贴不会再写
        tap(c, tag)
        assertEquals(1, tag.written.size)
    }

    @Test fun `cancelling or leaving the write tab stops waiting`() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        val tag = FakeTag()
        c.armWrite(listOf(textRecord("x")))
        c.disarm()
        tap(c, tag)
        c.armWrite(listOf(textRecord("x")))
        c.selectMode(NfcMode.READ)
        assertNull(c.state.value.armed)
        c.selectMode(NfcMode.WRITE)
        tap(c, tag)
        assertTrue(tag.written.isEmpty())
        // 读取页签里不能发起写入
        c.selectMode(NfcMode.READ)
        c.armWrite(listOf(textRecord("x")))
        assertNull(c.state.value.armed)
    }

    @Test fun `write problems`() = runTest {
        val c = controller()
        c.selectMode(NfcMode.WRITE)
        val cases = listOf(
            FakeTag(writeResult = NdefWriteResult.TooLarge(needed = 50, capacity = 46)) to JobProblem.TooLarge(50, 46),
            FakeTag(writeResult = NdefWriteResult.ReadOnly) to JobProblem.ReadOnly,
            FakeTag(writeResult = NdefWriteResult.NotNdef) to JobProblem.NotNdef,
            FakeTag(back = null) to JobProblem.Unverified,
            FakeTag(back = listOf(textRecord("y"))) to JobProblem.Mismatch,
        )
        for ((tag, problem) in cases) {
            c.armWrite(listOf(textRecord("x")))
            assertNull(c.state.value.done)
            assertEquals(JobOutcome(TagJob.WRITE, problem), tap(c, tag).done)
        }
    }

    // ── 管理标签 ──

    @Test fun `copying skips the source and writes its records to another tag`() = runTest {
        val c = controller()
        val source = FakeTag()
        tap(c, source)
        c.armManage("04:01", TagJob.COPY)
        tap(c, source)
        assertEquals(TagJob.COPY, c.state.value.armed)
        assertTrue(source.written.isEmpty())
        val other = FakeTag(uidHex = "04:02", back = listOf(textRecord("hi")))
        val s = tap(c, other)
        assertEquals(listOf(listOf(textRecord("hi"))), other.written)
        assertEquals(JobOutcome(TagJob.COPY), s.done)
        // 原来那张的内容还在，可以接着复制下一张
        assertTrue(s.read is ReadOutcome.Tag)
        c.armManage("04:01", TagJob.COPY)
        assertEquals(TagJob.COPY, c.state.value.armed)
    }

    @Test fun `erase, lock and passwords only touch the tag that was read`() = runTest {
        for (job in listOf(TagJob.ERASE, TagJob.LOCK, TagJob.SET_PASSWORD, TagJob.CLEAR_PASSWORD)) {
            val c = controller()
            val tag = FakeTag()
            tap(c, tag)
            c.armManage("04:01", job, "abcd".toByteArray())
            val other = FakeTag(uidHex = "04:02")
            assertEquals(JobOutcome(job, JobProblem.OtherTag), tap(c, other).done)
            assertEquals(emptyList<String>(), other.calls)
            assertTrue(c.state.value.read is ReadOutcome.Tag)

            c.armManage("04:01", job, "abcd".toByteArray())
            val s = tap(c, tag)
            assertEquals(JobOutcome(job), s.done)
            assertEquals(1, tag.calls.size)
            // 改过了，刚才读到的不再作数
            assertNull(s.read)
            if (job == TagJob.SET_PASSWORD || job == TagJob.CLEAR_PASSWORD) assertArrayEquals("abcd".toByteArray(), tag.password)
        }
    }

    @Test fun `a failed job keeps what was read`() = runTest {
        val c = controller()
        val tag = FakeTag(passwordResult = PasswordResult.WRONG, writeResult = NdefWriteResult.Failed("移开了"))
        tap(c, tag)
        c.armManage("04:01", TagJob.CLEAR_PASSWORD, "abcd".toByteArray())
        assertEquals(JobProblem.WrongPassword, tap(c, tag).done?.problem)
        c.armManage("04:01", TagJob.ERASE)
        val s = tap(c, tag)
        assertEquals(JobProblem.Failed("移开了"), s.done?.problem)
        assertTrue(s.read is ReadOutcome.Tag)
        assertEquals(HapticKind.REJECT, s.haptic)
        // 再贴就是重新读
        assertNull(tap(c, tag).done)
    }

    @Test fun `the reader is off only while emulating`() = runTest {
        val c = controller()
        assertTrue(c.state.value.readerWanted)
        c.selectMode(NfcMode.WRITE)
        assertTrue(c.state.value.readerWanted)
        c.selectMode(NfcMode.EMULATE)
        assertFalse(c.state.value.readerWanted)
        assertNull(tap(c, FakeTag()).read)
    }

    private companion object {
        fun tagSummary(techs: List<String> = listOf("NfcA", "Ndef"), ndef: NdefInfo? = defaultNdef()) = NfcTagSummary(
            uidHex = "04:01",
            techs = techs,
            typeLabel = "NTAG215",
            atqaHex = "4400",
            sakHex = "00",
            maxTransceiveLength = null,
            mifareClassic = null,
            ultralight = null,
            ndef = ndef,
        )

        fun defaultNdef() = NdefInfo("org.nfcforum.ndef.type2", 137, true, null, listOf(textRecord("hi")))

        fun cpuCard(
            transit: () -> TransitResult? = { TransitResult.NotTransitCard },
            payment: () -> Boolean? = { false },
            bank: () -> EmvResult? = { EmvResult.NotPaymentCard },
        ) = FakeTag(
            hasIsoDep = true,
            summary = { tagSummary(techs = listOf("IsoDep", "NfcA"), ndef = null) },
            transit = transit,
            payment = payment,
            bank = bank,
        )

        val bankCard = EmvCard(
            network = CardNetwork.UNIONPAY, apps = emptyList(), panLast4 = "1234", panLength = 19, expiry = null, effective = null,
            issuerCountry = 156, atc = 38, pinTries = null, cashBalanceMinor = null, log = emptyList(), logStatus = LogStatus.NONE, problem = null,
        )
    }

    @Test fun `a job confirmed for one tag is not armed after another tag was read`() = runTest {
        val c = controller()
        tap(c, FakeTag())
        // 确认框还开着，手机碰到了另一张
        val other = FakeTag(uidHex = "04:02", summary = { tagSummary().copy(uidHex = "04:02") })
        assertEquals("04:02", (tap(c, other).read as ReadOutcome.Tag).facts.uid)
        c.armManage("04:01", TagJob.LOCK)
        assertNull(c.state.value.armed)
        tap(c, other)
        assertEquals(emptyList<String>(), other.calls)
    }

    @Test fun `reading the same id again also invalidates the previous confirmation`() = runTest {
        val c = controller()
        val first = tap(c, FakeTag()).finished
        val second = FakeTag()
        val current = tap(c, second).finished
        c.armManage("04:01", TagJob.LOCK, expectedRead = first)
        assertNull(c.state.value.armed)
        c.armManage("04:01", TagJob.LOCK, expectedRead = current)
        assertEquals(TagJob.LOCK, c.state.value.armed)
        assertTrue(second.calls.isEmpty())
    }

    @Test fun `writing the tag that was read drops its old contents`() = runTest {
        for ((uid, back) in listOf("04:01" to listOf(textRecord("x")), "04:01" to null, "04:02" to listOf(textRecord("x")))) {
            val c = controller()
            tap(c, FakeTag())
            c.selectMode(NfcMode.WRITE)
            c.armWrite(listOf(textRecord("x")))
            val s = tap(c, FakeTag(uidHex = uid, back = back))
            assertEquals("$uid $back", uid == "04:01", s.read == null)
        }
    }
}
