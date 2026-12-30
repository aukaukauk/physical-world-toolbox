package dev.toolbox.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8SizeTest {
    @Test
    fun `typing around a split emoji keeps the encoded length`() {
        val alphabet = listOf("", "a", "\u0000", "\u07ff", "\u0800", "文", "🐾", "\ud800", "\udfff", "\udfff\ud800")
        for (len in listOf(0, 125, 127, 128, 129, 1024)) {
            val prefix = "复".repeat(len)
            for (a in alphabet) for (b in alphabet) {
                checkEdit(prefix + a, prefix + a + b)
                checkEdit(prefix + a + b, prefix + a)
                checkEdit(prefix + a, prefix + b)
                checkEdit(b + prefix, a + b + prefix)
                checkEdit(a + b + prefix, b + prefix)
            }
        }
    }

    @Test
    fun `a sequence of insertions removals and replacements agrees with the encoder`() {
        val rng = Random(8822)
        var old = "测".repeat(2048)
        var bytes = size(old)
        repeat(10_000) {
            val at = if (it % 3 == 0) rng.nextInt(old.length + 1) else old.length
            val width = rng.nextInt(minOf(10, at) + 1)
            val now = old.replaceRange(at - width, at, CharArray(rng.nextInt(11)) { rng.nextInt(65536).toChar() }.concatToString())
            bytes = editedUtf8Size(old, bytes, now)
            assertEquals(size(now), bytes)
            old = now
        }
    }

    private fun checkEdit(before: String, after: String) {
        assertEquals(size(after), editedUtf8Size(before, size(before), after))
        assertEquals(size(after), utf8ByteCount(after))
    }

    private fun size(text: String) = text.toByteArray(Charsets.UTF_8).size
}
