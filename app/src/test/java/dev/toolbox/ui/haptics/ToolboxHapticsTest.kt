package dev.toolbox.ui.haptics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolboxHapticsTest {

    private var now = 0L
    private val performed = mutableListOf<HapticKind>()
    private val log = mutableListOf<String>()
    private val haptics = ToolboxHaptics(sink = { performed += it }, log = { log += it }, clock = { now })

    @Test
    fun performsAndLogs() {
        assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.SELECTION, "OptionGroup"))
        assertEquals(listOf(HapticKind.SELECTION), performed)
        assertEquals("kind=SELECTION origin=OptionGroup result=PERFORMED", log.single())
    }

    @Test
    fun quietSuppressesEverythingUntilReleased() {
        val token = Any()
        haptics.quiet(token, "recording")
        assertTrue(haptics.isQuiet)
        for (kind in HapticKind.entries) assertEquals(HapticResult.QUIET, haptics.perform(kind, "x"))
        assertTrue(performed.isEmpty())
        assertTrue(log.last().endsWith("result=QUIET by=recording"))
        haptics.release(token)
        assertFalse(haptics.isQuiet)
        assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.CONFIRM, "RecordButton"))
    }

    @Test
    fun quietNeedsEveryTokenReleased() {
        val a = Any()
        val b = Any()
        haptics.quiet(a, "recording")
        haptics.quiet(b, "recording")
        haptics.release(a)
        assertTrue(haptics.isQuiet)
        haptics.release(b)
        assertFalse(haptics.isQuiet)
        // 多放一次不出错
        haptics.release(b)
    }

    @Test
    fun stepsAreThrottled() {
        assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.STEP, "StepperRow"))
        now = 30_000_000L
        assertEquals(HapticResult.THROTTLED, haptics.perform(HapticKind.STEP, "StepperRow"))
        now = 50_000_000L
        assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.STEP, "StepperRow"))
        assertEquals(2, performed.size)
    }

    @Test
    fun otherKindsAreNotThrottled() {
        repeat(3) { assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.SELECTION, "x")) }
    }

    @Test
    fun throttleIsPerKind() {
        haptics.perform(HapticKind.STEP, "x")
        assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.SELECTION, "x"))
    }

    @Test
    fun firstStepIsNeverThrottledEvenAtTimeZero() {
        now = Long.MIN_VALUE / 2
        assertEquals(HapticResult.PERFORMED, haptics.perform(HapticKind.STEP, "x"))
    }

    @Test
    fun silentDoesNothing() {
        val silent = ToolboxHaptics.silent()
        assertEquals(HapticResult.PERFORMED, silent.perform(HapticKind.CONFIRM, "x"))
    }
}
