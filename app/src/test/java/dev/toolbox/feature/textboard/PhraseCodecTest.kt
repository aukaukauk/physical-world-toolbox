package dev.toolbox.feature.textboard

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class PhraseCodecTest {
    @Test
    fun `board phrases keep the original wire format and ignore blanks after unescaping`() {
        val random = Random(175)
        val alphabet = listOf("n", "\\", "\n", "\r", " ", "啊", "🎋", "\t", "\u2002")
        repeat(500) {
            val phrases = List(random.nextInt(21)) {
                buildString { repeat(random.nextInt(95)) { append(alphabet.random(random)) } }
            }
            val saved = phrases.joinToString("\n") { it.replace("\\", "\\\\").replace("\n", "\\n") }
            assertEquals(saved, PhraseCodec.encode(phrases))
            assertEquals(phrases.filter { it.isNotBlank() }, PhraseCodec.decode(saved))
        }
        assertEquals(listOf("a\\", "bX", "\\n"), PhraseCodec.decode("a\\\nb\\X\n\\n\n\\\\n\n"))
    }
}
