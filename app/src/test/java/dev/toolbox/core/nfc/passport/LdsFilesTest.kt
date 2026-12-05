package dev.toolbox.core.nfc.passport

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class LdsFilesTest {
    @Test fun `file length comes from the TLV header`() {
        assertEquals(22, ldsFileLength("60145F01".hexToByteArray()))
        assertEquals(4 + 0x1234, ldsFileLength("75821234".hexToByteArray()))
        assertEquals(3 + 128, ldsFileLength("618180".hexToByteArray()))
    }

    @Test fun `files beyond two byte offsets are too large`() {
        assertFailure(PassportFailure.TOO_LARGE) { ldsFileLength("75827FFF".hexToByteArray()) }
        assertFailure(PassportFailure.TOO_LARGE) { ldsFileLength("7583010000".hexToByteArray()) }
        assertEquals(0x7FFF, ldsFileLength("75827FFB".hexToByteArray()))
    }

    @Test fun `an indefinite length is bad data`() {
        assertFailure(PassportFailure.BAD_DATA) { ldsFileLength("75800000".hexToByteArray()) }
    }

    private fun assertFailure(reason: PassportFailure, block: () -> Unit) {
        try {
            block()
            fail("应当失败")
        } catch (e: PassportException) {
            assertEquals(reason, e.reason)
        }
    }
}
