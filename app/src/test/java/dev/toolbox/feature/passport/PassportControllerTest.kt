package dev.toolbox.feature.passport

import dev.toolbox.core.nfc.passport.Dg1
import dev.toolbox.core.nfc.passport.PassportData
import dev.toolbox.core.nfc.passport.PassportFailure
import dev.toolbox.core.nfc.passport.PassportProgress
import dev.toolbox.core.nfc.passport.PassportResult
import dev.toolbox.core.nfc.passport.PassportStage
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassportControllerTest {
    /** 假护照：[script] 拿到进度回调，按需要先推几次进度，再给出结果。 */
    private class FakeBook(
        override val hasIsoDep: Boolean = true,
        val script: ((PassportProgress) -> Unit) -> PassportResult? = { PassportResult.Read(fullData) },
    ) : PassportHandle {
        val keys = mutableListOf<String>()
        override fun read(keyInput: String, onProgress: (PassportProgress) -> Unit): PassportResult? {
            keys += keyInput
            return script(onProgress)
        }
    }

    private fun TestScope.controller() = PassportController(this, StandardTestDispatcher(testScheduler))

    private fun PassportController.fill() {
        setNumber("L898902C")
        setBirth("19690806")
        setExpiry("19940623")
    }

    @Test fun `a tap before arming only shows a hint`() = runTest {
        val c = controller()
        c.fill()
        val book = FakeBook()
        c.onTag(book)
        testScheduler.advanceUntilIdle()
        assertTrue(c.state.value.unarmedTap)
        assertTrue(book.keys.isEmpty())
        assertNull(c.state.value.result)
    }

    @Test fun `arming needs valid inputs`() = runTest {
        val c = controller()
        c.setNumber("L898902C")
        c.setBirth("1969080")
        c.arm()
        assertFalse(c.state.value.armed)
    }

    @Test fun `an armed read uses the key and ends disarmed`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        assertTrue(c.state.value.armed)
        val book = FakeBook()
        c.onTag(book)
        assertTrue(c.state.value.busy)
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertEquals(listOf("L898902C<369080619406236"), book.keys)
        assertFalse(s.busy)
        assertFalse(s.armed)
        assertEquals(1, s.finished)
        val read = s.result as PassportOutcome.Read
        assertTrue(read.complete)
        assertEquals(PhotoView.Unreadable, read.report.photo)
        // SOD 不是合法的签名对象：核对卡片照样有，签名一行写解析不了
        assertEquals(SignatureRow.Unreadable, read.report.check!!.signature)
        // 读完再贴不会重读
        c.onTag(book)
        testScheduler.advanceUntilIdle()
        assertEquals(1, book.keys.size)
        assertTrue(c.state.value.unarmedTap)
    }

    @Test fun `only one passport at a time`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        val first = FakeBook()
        val second = FakeBook()
        c.onTag(first)
        c.onTag(second)
        testScheduler.advanceUntilIdle()
        assertEquals(1, first.keys.size)
        assertEquals(0, second.keys.size)
        assertFalse(c.state.value.unarmedTap)
    }

    @Test fun `editing an input disarms`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.setExpiry("1994062")
        assertFalse(c.state.value.armed)
        val book = FakeBook()
        c.onTag(book)
        testScheduler.advanceUntilIdle()
        assertTrue(book.keys.isEmpty())
        // 内容没变的输入不撤
        c.setExpiry("19940623")
        c.arm()
        c.setExpiry("19940623")
        assertTrue(c.state.value.armed)
    }

    @Test fun `progress shows the stage, the percentage and the text early`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        val seen = mutableListOf<PassportUiState>()
        val book = FakeBook(script = { progress ->
            progress(PassportProgress(PassportStage.DG1))
            seen += c.state.value
            progress(PassportProgress(PassportStage.DG1, data = textOnly))
            seen += c.state.value
            progress(PassportProgress(PassportStage.DG2, 42, 100, textOnly))
            seen += c.state.value
            PassportResult.Read(fullData)
        })
        c.onTag(book)
        testScheduler.advanceUntilIdle()
        assertEquals(PassportStage.DG1, seen[0].stage)
        assertNull(seen[0].result)
        val early = seen[1].result as PassportOutcome.Read
        assertFalse(early.complete)
        assertNull(early.report.check)
        assertEquals(PassportStage.DG2, seen[2].stage)
        assertEquals(42, seen[2].percent)
        assertTrue(seen.all { it.busy })
        assertEquals(1, c.state.value.finished)
    }

    @Test fun `losing the passport midway keeps the text and stays armed`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(FakeBook(script = { PassportResult.Read(textOnly, PassportStage.SOD, PassportFailure.LOST) }))
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        val read = s.result as PassportOutcome.Read
        assertEquals(PassportStage.SOD, read.stoppedAt)
        assertEquals(PassportFailure.LOST, read.stopReason)
        assertEquals(PhotoView.NotRead, read.report.photo)
        assertEquals(SignatureRow.NotRead, read.report.check!!.signature)
        assertTrue(s.armed)
        // 再贴一次直接重读
        val again = FakeBook()
        c.onTag(again)
        testScheduler.advanceUntilIdle()
        assertEquals(1, again.keys.size)
        assertTrue((c.state.value.result as PassportOutcome.Read).complete)
    }

    @Test fun `a wrong key stops waiting`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(FakeBook(script = { PassportResult.Failed(PassportFailure.BAC_REJECTED, 0x6300, paceAdvertised = true) }))
        testScheduler.advanceUntilIdle()
        assertEquals(PassportOutcome.Failed(PassportFailure.BAC_REJECTED, 0x6300, true), c.state.value.result)
        assertFalse(c.state.value.armed)
        assertEquals(1, c.state.value.finished)
    }

    @Test fun `a card without IsoDep is not read`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        val book = FakeBook(hasIsoDep = false)
        c.onTag(book)
        testScheduler.advanceUntilIdle()
        assertEquals(PassportOutcome.Failed(PassportFailure.NO_ISODEP), c.state.value.result)
        assertTrue(book.keys.isEmpty())
        assertTrue(c.state.value.armed)
    }

    @Test fun `no connection and errors before the text are connect failures`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(FakeBook(script = { null }))
        testScheduler.advanceUntilIdle()
        assertEquals(PassportOutcome.ConnectFailed, c.state.value.result)
        c.onTag(FakeBook(script = { throw IllegalStateException(IOException()) }))
        testScheduler.advanceUntilIdle()
        assertEquals(PassportOutcome.ConnectFailed, c.state.value.result)
        assertFalse(c.state.value.busy)
    }

    @Test fun `an error after the text keeps what was read`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(FakeBook(script = { progress ->
            progress(PassportProgress(PassportStage.SOD, data = textOnly))
            throw SecurityException("tag out of date")
        }))
        testScheduler.advanceUntilIdle()
        val read = c.state.value.result as PassportOutcome.Read
        assertEquals(PassportStage.SOD, read.stoppedAt)
        assertEquals(PassportFailure.LOST, read.stopReason)
    }

    @Test fun `cancelling stops before the next command and counts nothing`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        var reachedAfterCancel = false
        c.onTag(FakeBook(script = { progress ->
            progress(PassportProgress(PassportStage.DG1, data = textOnly))
            c.cancel()
            progress(PassportProgress(PassportStage.SOD, data = textOnly))
            reachedAfterCancel = true
            PassportResult.Read(fullData)
        }))
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertFalse(reachedAfterCancel)
        assertFalse(s.busy)
        assertFalse(s.armed)
        assertEquals(0, s.finished)
        assertFalse((s.result as PassportOutcome.Read).complete)
    }

    /** 像系统的连接那一层一样：回调里抛出的 IllegalStateException（取消也是）被接住，当成连不上返回 null。 */
    private fun swallowing(script: ((PassportProgress) -> Unit) -> PassportResult?) = FakeBook(script = { progress ->
        try {
            script(progress)
        } catch (_: IllegalStateException) {
            null
        }
    })

    @Test fun `cancelling after the text is not mistaken for a lost passport`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(swallowing { progress ->
            progress(PassportProgress(PassportStage.DG1, data = textOnly))
            c.cancel()
            progress(PassportProgress(PassportStage.SOD, data = textOnly))
            PassportResult.Read(fullData)
        })
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertFalse(s.busy)
        assertFalse(s.armed)
        assertEquals(0, s.finished)
        val read = s.result as PassportOutcome.Read
        assertFalse(read.complete)
        assertNull(read.stopReason)
    }

    @Test fun `cancelling during authentication is not a connect failure`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(swallowing { progress ->
            c.cancel()
            progress(PassportProgress(PassportStage.AUTH))
            PassportResult.Failed(PassportFailure.BAC_REJECTED)
        })
        testScheduler.advanceUntilIdle()
        val s = c.state.value
        assertFalse(s.busy)
        assertEquals(0, s.finished)
        assertNull(s.result)
    }

    @Test fun `a new read drops the previous result`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(FakeBook(script = { PassportResult.Read(textOnly, PassportStage.SOD, PassportFailure.LOST) }))
        testScheduler.advanceUntilIdle()
        assertTrue(c.state.value.result is PassportOutcome.Read)
        c.onTag(FakeBook())
        assertTrue(c.state.value.busy)
        assertNull(c.state.value.result)
        testScheduler.advanceUntilIdle()
        assertTrue((c.state.value.result as PassportOutcome.Read).complete)
    }

    @Test fun `clear removes the result and keeps the inputs`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        c.onTag(FakeBook())
        testScheduler.advanceUntilIdle()
        c.clear()
        assertNull(c.state.value.result)
        assertEquals("L898902C", c.state.value.number)
        assertTrue(c.state.value.input is MrzInputCheck.Ok)
    }

    @Test fun `clear does nothing while a passport is being read`() = runTest {
        val c = controller()
        c.fill()
        c.arm()
        var afterClear: PassportUiState? = null
        c.onTag(FakeBook(script = { progress ->
            progress(PassportProgress(PassportStage.DG1, data = textOnly))
            c.clear()
            afterClear = c.state.value
            progress(PassportProgress(PassportStage.DG2, data = PassportData(dg1, ByteArray(4), sod = fullData.sod)))
            PassportResult.Read(fullData)
        }))
        testScheduler.advanceUntilIdle()
        // 读取中清除会被下一个文件或读完时的结果悄悄写回来，所以读取中不清
        assertTrue(afterClear!!.result is PassportOutcome.Read)
        assertTrue((c.state.value.result as PassportOutcome.Read).complete)
    }

    private companion object {
        val dg1 = Dg1("X", listOf("X"), null)
        val textOnly = PassportData(dg1, ByteArray(4))
        val fullData = PassportData(dg1, ByteArray(4), sod = "7703010203".hexToByteArray(), dg2 = "7504FFD8FF00".hexToByteArray())
    }
}
