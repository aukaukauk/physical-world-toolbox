package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class PastedTextTest {

    @Test
    fun `single line fields drop line breaks but keep spaces`() {
        assertEquals("correct horse", pastedText("correct horse\r\n", singleLine = true))
        assertEquals("a b c", pastedText("\na\r\nb\n\nc", singleLine = true))
        assertEquals(" pass word ", pastedText(" pass word ", singleLine = true))
        assertEquals("", pastedText("\n", singleLine = true))
    }

    @Test
    fun `multi line fields keep the text as it is`() {
        assertEquals("a\r\nb\n", pastedText("a\r\nb\n", singleLine = false))
    }
}
