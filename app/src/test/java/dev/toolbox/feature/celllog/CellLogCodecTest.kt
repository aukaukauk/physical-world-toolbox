package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.feature.celllog.CellLogFixtures.bookOf
import dev.toolbox.feature.celllog.CellLogFixtures.loggedLte
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CellLogCodecTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val full = LoggedCell(
        rat = CellRat.LTE,
        mcc = "460",
        mnc = "00",
        cellId = 123_456_789L,
        areaCode = 21514,
        pci = 214,
        channel = 1300,
        band = "B3",
        operator = "中国移动",
        served = true,
        firstSeenMillis = 1_796_000_000_000L,
        lastSeenMillis = 1_796_454_000_000L,
        visits = 7,
        bestDbm = -88,
        points = listOf(
            CellPoint(39.90421, 116.40739, 8, -88, 12, 1_796_454_000_000L),
            CellPoint(-33.86785, -151.20732, null, null, null, 1_796_000_000_000L),
        ),
    )

    private val sparse = LoggedCell(
        rat = CellRat.GSM,
        mcc = "460",
        mnc = "01",
        cellId = 4321L,
        areaCode = 9876,
        pci = null,
        channel = null,
        band = null,
        operator = null,
        served = false,
        firstSeenMillis = 0L,
        lastSeenMillis = 0L,
        visits = 1,
        bestDbm = null,
        points = emptyList(),
    )

    private fun loaded(result: LoadResult): LoadResult.Loaded {
        assertTrue("应当读到：$result", result is LoadResult.Loaded)
        return result as LoadResult.Loaded
    }

    @Test
    fun `a book survives encoding and decoding`() {
        val book = bookOf(full, sparse, loggedLte(cellId = 5, rat = CellRat.NR, band = "n41/n78"))
        val back = loaded(CellLogCodec.decode(CellLogCodec.encode(book)))
        assertEquals(book, back.book)
        assertEquals(0, back.badLines)
    }

    @Test
    fun `tabs, newlines and semicolons in names become spaces`() {
        val odd = full.copy(operator = "A\tB;C\nD")
        val back = loaded(CellLogCodec.decode(CellLogCodec.encode(bookOf(odd))))
        assertEquals(odd.copy(operator = "A B C D"), back.book.cells.values.single())
    }

    @Test
    fun `the file starts with the magic and version`() {
        assertTrue(CellLogCodec.encode(CellLogBook()).startsWith("celllog\t1\n"))
    }

    @Test
    fun `an empty text is an empty book`() {
        assertEquals(CellLogBook(), loaded(CellLogCodec.decode("")).book)
        assertEquals(CellLogBook(), loaded(CellLogCodec.decode("celllog\t1\n")).book)
    }

    @Test
    fun `a newer version is refused`() {
        assertEquals(LoadResult.TooNew, CellLogCodec.decode("celllog\t2\nwhatever\n"))
    }

    @Test
    fun `something that is not a cell log is unreadable`() {
        assertEquals(LoadResult.Unreadable, CellLogCodec.decode("hello\n"))
        assertEquals(LoadResult.Unreadable, CellLogCodec.decode("celllog\tx\n"))
    }

    @Test
    fun `a garbled line is skipped and counted`() {
        val good = CellLogCodec.encode(bookOf(full, sparse))
        val lines = good.trimEnd('\n').split('\n')
        val text = (listOf(lines[0], lines[1], "garbage\tline", lines[2]) + listOf("")).joinToString("\n")
        val back = loaded(CellLogCodec.decode(text))
        assertEquals(1, back.badLines)
        assertEquals(bookOf(full, sparse), back.book)
    }

    @Test
    fun `lines with bad numbers or a GSM cell without its area are skipped`() {
        val good = CellLogCodec.encode(bookOf(full)).trimEnd('\n').split('\n')[1]
        val badPoint = good.replace("39.90421", "north")
        val gsmNoLac = CellLogCodec.encode(bookOf(sparse)).trimEnd('\n').split('\n')[1].replace("\t9876\t", "\t\t")
        val back = loaded(CellLogCodec.decode("celllog\t1\n$badPoint\n$gsmNoLac\n"))
        assertEquals(2, back.badLines)
        assertTrue(back.book.cells.isEmpty())
    }

    @Test
    fun `windows line endings are accepted`() {
        val text = CellLogCodec.encode(bookOf(full)).replace("\n", "\r\n")
        assertEquals(bookOf(full), loaded(CellLogCodec.decode(text)).book)
    }

    // ── 文件 ──

    @Test
    fun `a missing file is an empty book`() {
        val store = FileCellLogStore(File(temp.root, "celllog/cells.tsv"))
        assertEquals(CellLogBook(), loaded(store.load()).book)
    }

    @Test
    fun `saving creates the folder and replaces the file without leaving the temporary one`() {
        val file = File(temp.root, "celllog/cells.tsv")
        val store = FileCellLogStore(file)
        store.save(bookOf(full))
        store.save(bookOf(full, sparse))
        assertEquals(bookOf(full, sparse), loaded(store.load()).book)
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test
    fun `a file from a newer version loads as too new`() {
        val file = temp.newFile("cells.tsv")
        file.writeText("celllog\t9\n")
        assertEquals(LoadResult.TooNew, FileCellLogStore(file).load())
    }

    @Test
    fun `discarding moves the unreadable file aside and leaves room for a new book`() {
        val file = File(temp.root, "celllog/cells.tsv")
        file.parentFile!!.mkdirs()
        file.writeText("not a cell log\n")
        val store = FileCellLogStore(file)
        assertEquals(LoadResult.Unreadable, store.load())
        store.discard()
        assertFalse(file.exists())
        assertEquals("not a cell log\n", File(file.path + ".bad").readText())
        assertEquals(CellLogBook(), loaded(store.load()).book)
        // 再挪一次时替换掉上一份留底
        file.writeText("again\n")
        store.discard()
        assertEquals("again\n", File(file.path + ".bad").readText())
        // 没有文件时什么也不做
        store.discard()
    }
}
