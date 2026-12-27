package dev.toolbox.feature.hid

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DuckyRunnerTest {

    private val sent = mutableListOf<String>()
    private val started = mutableListOf<Int>()

    /** 报告写成一串十六进制：编号和去掉末尾零的内容。 */
    private fun note(id: Int, data: ByteArray) {
        sent += "$id:" + data.toList().dropLastWhile { it == 0.toByte() }.joinToString(" ") { "%02X".format(it) }
    }

    private suspend fun run(script: String, gap: Long = 10, wait: suspend () -> Unit = {}) =
        DuckyRunner(::note, gap, { started += it }, wait).run(parseDucky(script))

    private fun TestScope.elapsed() = currentTime

    @Test
    fun `a combination goes down and up`() = runTest {
        run("REM x\nGUI r")
        assertEquals(listOf("1:08 00 15", "1:"), sent)
        assertEquals(listOf(1), started)
        assertEquals(20, elapsed())
    }

    @Test
    fun `text is typed and enter follows`() = runTest {
        run("STRINGLN Ab")
        assertEquals(listOf("1:02 00 04", "1:", "1:00 00 05", "1:", "1:00 00 28", "1:"), sent)
    }

    @Test
    fun `string delay covers only the next text`() = runTest {
        run("STRING_DELAY 100\nSTRING ab\nSTRING ab")
        // 第一段每个字 10 + 100，第二段每个字 20
        assertEquals(2 * 110 + 2 * 20L, elapsed())
    }

    @Test
    fun `default delay comes before each later command`() = runTest {
        run("DELAY 5\nDEFAULT_DELAY 50\nDELAY 5\nDELAY 5")
        assertEquals(5 + 55 + 55L, elapsed())
    }

    @Test
    fun `held keys stay in every report until released`() = runTest {
        run("HOLD SHIFT\nHOLD a\nRIGHT\nRELEASE a\nRELEASE SHIFT")
        assertEquals(listOf("1:02", "1:02 00 04", "1:02 00 04 4F", "1:02 00 04", "1:02", "1:"), sent)
    }

    @Test
    fun `keys still held at the end are let go`() = runTest {
        run("HOLD LEFTCLICK\nMOUSEMOVE 5 0")
        assertEquals(listOf("2:01", "2:01 05", "1:", "2:"), sent)
    }

    @Test
    fun `long mouse moves are split and add up`() = runTest {
        val moves = mutableListOf<Pair<Int, Int>>()
        DuckyRunner({ _, d -> moves += d[1].toInt() to d[2].toInt() }, 1, {}, {}).run(parseDucky("MOUSEMOVE 300 -200"))
        assertEquals(3, moves.size)
        assertEquals(300 to -200, moves.sumOf { it.first } to moves.sumOf { it.second })
        assertTrue(moves.all { it.first <= MOUSE_AXIS_LIMIT })
    }

    @Test
    fun `repeat does the previous command again`() = runTest {
        run("TAB\nREM between\nREPEAT 2")
        assertEquals(6, sent.size)
        assertEquals(listOf(0, 2), started)
    }

    @Test
    fun `alt codes use the keypad while alt is down`() = runTest {
        run("ALTCHAR 60")
        assertEquals(listOf("1:04", "1:04 00 5E", "1:04", "1:04 00 62", "1:04", "1:"), sent)
    }

    @Test
    fun `sysrq keeps print screen down`() = runTest {
        run("SYSRQ b")
        assertEquals(listOf("1:04 00 46", "1:04 00 46 05", "1:"), sent)
    }

    @Test
    fun `media and globe use the consumer report`() = runTest {
        run("MEDIA MUTE\nGLOBE d")
        assertEquals(listOf("3:E2", "3:", "3:9D 02", "1:00 00 07", "1:", "3:"), sent)
    }

    @Test
    fun `waiting blocks until the button is pressed`() = runTest {
        val button = CompletableDeferred<Unit>()
        val job = launch { run("WAIT_FOR_BUTTON_PRESS\nENTER") { button.await() } }
        runCurrent()
        assertTrue(sent.isEmpty())
        button.complete(Unit)
        job.join()
        assertEquals(2, sent.size)
    }
}
