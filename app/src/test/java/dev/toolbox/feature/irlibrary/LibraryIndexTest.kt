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
        macros = listOf(
            Macro("开机: 静音", "lq3x9k", listOf(MacroStep(0, 1, 2_000), MacroStep(4, 3, 500))),
            Macro("关 机", "lq3xa0", listOf(MacroStep(11, 20, 10_000))),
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
        assertEquals(listOf(RemoteEntry("a", "好的", "a.ir", 3, null)), index.remotes)
        // 次数 0、下标越界、等待不在档位范围里的步骤丢掉
        assertEquals(listOf(Macro("好宏", "a", listOf(MacroStep(2, 2, 500)))), index.macros)
    }

    @Test
    fun `a macro left without valid steps is dropped`() {
        val text = "remote: a\ntitle: t\nfile: f\ncount: 1\nmacro: m\nmacro_remote: a\nstep: 5 1 500\n"
        assertTrue(decodeIndex(text).macros.isEmpty())
    }

    @Test
    fun `removing a remote removes its macros`() {
        val index = sample.withoutRemote("lq3x9k")
        assertEquals(listOf("lq3xa0"), index.remotes.map { it.id })
        assertEquals(listOf("关 机"), index.macros.map { it.name })
    }

    @Test
    fun `macros are removed by their position within one remote`() {
        val index = sample
            .withMacro(Macro("第二个", "lq3x9k", listOf(MacroStep(1, 1, 500))))
            .withoutMacro("lq3x9k", 0)
        assertEquals(listOf("第二个"), index.macrosFor("lq3x9k").map { it.name })
        assertEquals(listOf("关 机"), index.macrosFor("lq3xa0").map { it.name })
        assertEquals(index, index.withoutMacro("lq3x9k", 5))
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
