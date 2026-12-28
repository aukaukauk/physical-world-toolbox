package dev.toolbox.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** 直接拼出来的和 `String.format` 一个字不差。 */
class PhraseTest {

    private fun check(pattern: String, vararg args: String) =
        assertEquals(pattern, String.format(Locale.ROOT, pattern, *args), Phrase(pattern)(*args))

    @Test
    fun `placeholders are filled in like String format does`() {
        check("峰值 %1\$s", "98 Hz")
        check("%1\$s\u00A0dB", "+4")
        check("%s Hz", "440.0")
        check("%1\$s · %2\$s", "a", "b")
        check("%2\$s · %1\$s · %2\$s", "a", "b")
        check("%s 和 %s", "a", "b")
        check("%2\$s %s %s", "a", "b")
        check("没有占位符")
        check("", "a")
        check("%1\$s", "")
    }

    @Test
    fun `whole numbers are passed as text`() {
        assertEquals(String.format(Locale.ROOT, "1/%1\$d s", 125), Phrase("1/%1\$d s")("125"))
        assertEquals(String.format(Locale.ROOT, "%d km", -40), Phrase("%d km")("-40"))
    }

    @Test
    fun `percent signs stay percent signs`() {
        check("%1\$s%%", "23")
        check("%%", "a")
        check("%%1\$s", "a")
        // 填进去的文字里有格式符号时原样写
        check("%1\$s", "%2\$s %% \$")
    }

    @Test
    fun `anything else falls back to String format`() {
        check("%1\$5s|", "a")
        check("%1\$-5s|", "a")
        check("%1\$S", "a")
    }
}
