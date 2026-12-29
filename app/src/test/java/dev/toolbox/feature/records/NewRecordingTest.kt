package dev.toolbox.feature.records

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewRecordingTest {

    @Test
    fun `the choices go from every reading to the slowest`() {
        assertTrue(RecordInterval.entries.zipWithNext().all { (a, b) -> a.millis < b.millis })
    }

    @Test
    fun `sensors run five times as fast as rows are written, but at least once a second`() {
        assertNull(NewRecording.periodMicros(RecordInterval.ALL))
        assertEquals(100_000, NewRecording.periodMicros(RecordInterval.HALF_SECOND))
        assertEquals(200_000, NewRecording.periodMicros(RecordInterval.SECOND))
        assertEquals(400_000, NewRecording.periodMicros(RecordInterval.TWO_SECONDS))
        for (interval in RecordInterval.entries.filter { it.millis >= 5_000 }) assertEquals(1_000_000, NewRecording.periodMicros(interval))
    }
}
