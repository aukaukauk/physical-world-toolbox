package dev.toolbox.feature.bankcard

import dev.toolbox.core.nfc.emv.CardNetwork
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvProblem
import dev.toolbox.core.nfc.emv.EmvResult
import dev.toolbox.core.nfc.emv.EmvStep
import dev.toolbox.core.nfc.emv.LogStatus
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BankCardControllerTest {
    private class FakeCard(
        override val hasIsoDep: Boolean = true,
        val result: () -> EmvResult? = { EmvResult.Card(card) },
    ) : BankCardHandle {
        var reads = 0
        override fun read(): EmvResult? {
            reads++
            return result()
        }
    }

    private fun TestScope.controller() = BankCardController(this, StandardTestDispatcher(testScheduler))

    @Test fun `a card is read on the io dispatcher and shown`() = runTest {
        val c = controller()
        val tag = FakeCard()
        c.onTag(tag)
        assertTrue(c.state.value.busy)
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertFalse(s.busy)
        assertEquals(BankCardOutcome.Read(card), s.result)
        assertEquals(1, tag.reads)
    }

    @Test fun `only one card at a time`() = runTest {
        val c = controller()
        val first = FakeCard()
        val second = FakeCard(result = { EmvResult.NotPaymentCard })
        c.onTag(first)
        c.onTag(second)
        testScheduler.advanceUntilIdle()
        assertEquals(1, first.reads)
        assertEquals(0, second.reads)
        assertEquals(BankCardOutcome.Read(card), c.state.value.result)
        // 读完以后可以再读下一张
        c.onTag(second)
        testScheduler.advanceUntilIdle()
        assertEquals(BankCardOutcome.NotPaymentCard, c.state.value.result)
    }

    @Test fun `a tag without IsoDep is not a bank card chip`() = runTest {
        val c = controller()
        val tag = FakeCard(hasIsoDep = false)
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(BankCardOutcome.NotCpuCard, c.state.value.result)
        assertEquals(0, tag.reads)
        assertFalse(c.state.value.busy)
    }

    @Test fun `no connection and thrown errors both read as connect failed`() = runTest {
        val c = controller()
        c.onTag(FakeCard(result = { null }))
        testScheduler.advanceUntilIdle()
        assertEquals(BankCardOutcome.ConnectFailed, c.state.value.result)
        c.onTag(FakeCard(result = { throw IllegalStateException(IOException()) }))
        testScheduler.advanceUntilIdle()
        assertEquals(BankCardOutcome.ConnectFailed, c.state.value.result)
        assertFalse(c.state.value.busy)
    }

    @Test fun `reader results map to outcomes`() = runTest {
        val c = controller()
        c.onTag(FakeCard(result = { EmvResult.Failed(EmvProblem(EmvStep.SELECT, 0x6985)) }))
        testScheduler.advanceUntilIdle()
        assertEquals(BankCardOutcome.Failed(EmvProblem(EmvStep.SELECT, 0x6985)), c.state.value.result)
    }

    @Test fun `clear removes the result`() = runTest {
        val c = controller()
        c.onTag(FakeCard())
        testScheduler.advanceUntilIdle()
        c.clear()
        assertNull(c.state.value.result)
    }

    @Test fun `paused page ignores cards`() = runTest {
        val c = controller()
        c.toggleListening()
        assertFalse(c.state.value.listening)
        val tag = FakeCard()
        c.onTag(tag)
        testScheduler.advanceUntilIdle()
        assertEquals(0, tag.reads)
        assertNull(c.state.value.result)
        c.toggleListening()
        assertTrue(c.state.value.listening)
    }

    @Test fun `pausing mid read still shows the card that was being read`() = runTest {
        val c = controller()
        c.onTag(FakeCard())
        c.toggleListening()
        testScheduler.advanceUntilIdle()
        assertFalse(c.state.value.listening)
        assertFalse(c.state.value.busy)
        assertEquals(BankCardOutcome.Read(card), c.state.value.result)
    }

    private companion object {
        val card = EmvCard(
            CardNetwork.UNIONPAY, emptyList(), "1234", 16, null, null, null, null, null, null,
            emptyList(), LogStatus.NONE, null,
        )
    }
}
