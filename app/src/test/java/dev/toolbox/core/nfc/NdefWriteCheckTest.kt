package dev.toolbox.core.nfc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NdefWriteCheckTest {
    @Test
    fun readOnlyTakesPrecedenceOverCapacity() {
        assertEquals(NdefWriteResult.ReadOnly, checkNdefWrite(9, 8, writable = false))
    }

    @Test
    fun exactFitAndSmallerMessagesCanBeWritten() {
        assertNull(checkNdefWrite(8, 8, writable = true))
        assertNull(checkNdefWrite(7, 8, writable = true))
    }

    @Test
    fun tooLargeReportsEncodedSizeAndCapacity() {
        assertEquals(NdefWriteResult.TooLarge(9, 8), checkNdefWrite(9, 8, writable = true))
    }
}
