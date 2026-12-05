package dev.toolbox.feature.armeasure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** AR 取景框的 GL 线程：开始离开时不能在主线程上等 GL 线程，离开被打断要能接着画。 */
class ArGlRunTest {

    @Test
    fun `leaving only stops drawing and never waits for the GL thread`() {
        val s = glSwitch(GlRun.RUNNING, GlRun.IDLE)
        assertEquals(GlSwitch(GlRun.IDLE, continuous = false), s)
        assertFalse(s.pause)
    }

    @Test
    fun `an interrupted leave draws continuously again without a resume`() {
        assertEquals(GlSwitch(GlRun.RUNNING, continuous = true), glSwitch(GlRun.IDLE, GlRun.RUNNING))
    }

    @Test
    fun `going to the background while leaving pauses`() {
        assertEquals(GlSwitch(GlRun.PAUSED, pause = true), glSwitch(GlRun.IDLE, GlRun.PAUSED))
    }

    @Test
    fun `a view that was not drawing does not start drawing because the page leaves`() {
        assertEquals(GlSwitch(GlRun.PAUSED), glSwitch(GlRun.PAUSED, GlRun.IDLE))
        // 刚建好就在离开（打开途中返回）：照旧暂停
        assertEquals(GlSwitch(GlRun.PAUSED, pause = true), glSwitch(null, GlRun.IDLE))
    }

    @Test
    fun `starting and stopping as before`() {
        assertEquals(GlSwitch(GlRun.RUNNING, resume = true, continuous = true), glSwitch(null, GlRun.RUNNING))
        assertEquals(GlSwitch(GlRun.RUNNING, resume = true, continuous = true), glSwitch(GlRun.PAUSED, GlRun.RUNNING))
        assertEquals(GlSwitch(GlRun.PAUSED, pause = true), glSwitch(GlRun.RUNNING, GlRun.PAUSED))
        assertEquals(GlSwitch(GlRun.PAUSED, pause = true), glSwitch(null, GlRun.PAUSED))
    }

    @Test
    fun `no change does nothing`() {
        GlRun.entries.forEach { assertEquals(GlSwitch(it), glSwitch(it, it)) }
    }

    @Test
    fun `the page asks for idle only while leaving in the foreground`() {
        assertEquals(GlRun.RUNNING, glRunFor(active = true, leaving = false, hostStarted = true))
        assertEquals(GlRun.IDLE, glRunFor(active = false, leaving = true, hostStarted = true))
        // 返回途中按了 Home：暂停，不留着 GL 线程
        assertEquals(GlRun.PAUSED, glRunFor(active = false, leaving = true, hostStarted = false))
        assertEquals(GlRun.PAUSED, glRunFor(active = false, leaving = false, hostStarted = true))
    }
}
