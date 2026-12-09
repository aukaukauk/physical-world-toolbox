package dev.toolbox.feature.irlibrary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryIndexTest {

    private val sample = LibraryIndex(
        remotes = listOf(
            RemoteEntry("lq3x9k", "客厅 电视: 三星", "Samsung TV.ir", 32, "NECext"),
            RemoteEntry("lq3xa0", "空调", "", 12, null),
        ),
    )

    @Test
    fun `encoding then decoding gives back the same index`() {
        assertEquals(sample, decodeIndex(encodeIndex(sample)))
    }

    @Test
    fun `the index starts with its own file header`() {
        val lines = encodeIndex(sample).lines()
        assertEquals("Filetype: Toolbox IR library index", lines[0])
        assertEquals("Version: 1", lines[1])
    }

    @Test
    fun `empty text is an empty index`() {
        assertEquals(LibraryIndex(), decodeIndex(""))
    }

    @Test
    fun `broken entries are dropped and the rest kept`() {
        val text = listOf(
            "Filetype: Toolbox IR library index",
            "Version: 1",
            "remote: a",
            "title: 好的",
            "file: a.ir",
            "count: 3",
            "colour: red",
            "remote: b",
            "file: b.ir",
            "count: 5",
            "macro: 指向不存在的遥控器",
            "macro_remote: zz",
            "step: 0 1 500",
            "macro: 好宏",
            "macro_remote: a",
            "step: 1 0 500",
            "step: 2 2 500",
            "step: 3 1 500",
            "step: 0 1 50",
        ).joinToString("\n")
        val index = decodeIndex(text)
        // 旧版本存下的宏整段跳过，不影响遥控器
        assertEquals(listOf(RemoteEntry("a", "好的", "a.ir", 3, null)), index.remotes)
    }

    @Test
    fun `removing a remote keeps the others`() {
        val index = sample.withoutRemote("lq3x9k")
        assertEquals(listOf("lq3xa0"), index.remotes.map { it.id })
    }

    @Test
    fun `line breaks in values become spaces`() {
        val index = LibraryIndex(remotes = listOf(RemoteEntry("a", "两\n行", "x\r\ny.ir", 1, null)))
        val back = decodeIndex(encodeIndex(index))
        assertEquals("两 行", back.remotes.single().title)
        assertEquals(1, back.remotes.size)
    }

    @Test
    fun `titles come from file names without the extension`() {
        assertEquals("Samsung TV", titleFromFileName("Samsung TV.ir"))
        assertEquals("sony", titleFromFileName("sony.csv"))
        assertEquals(".ir", titleFromFileName(".ir"))
        assertEquals("a".repeat(40), titleFromFileName("a".repeat(50) + ".ir"))
        assertNull(titleFromFileName(null))
        assertNull(titleFromFileName("  "))
    }

    @Test
    fun `new ids are base 36 milliseconds with a letter added on a clash`() {
        val base = 1_700_000_000_000L.toString(36)
        assertEquals(base, newRemoteId(1_700_000_000_000L, emptySet()))
        assertEquals(base + "a", newRemoteId(1_700_000_000_000L, setOf(base)))
        assertEquals(base + "b", newRemoteId(1_700_000_000_000L, setOf(base, base + "a")))
    }
}
