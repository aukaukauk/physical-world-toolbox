package dev.toolbox.feature.lightcode

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

class DotCodeTest {
    private val handheld = DotCodeTestCamera(
        fill = 0.7f, roll = 7f, tiltX = 12f, tiltY = -15f, blur = 2.2f, noise = 0.03f,
        gains = listOf(1.05f, 1f, 0.8f), shade = 0.3f, glare = 0.2f, bend = 0.01f,
    )

    private fun frame(seed: Int) = Random(seed).nextBytes(DotCodeCodec.frameBytes)

    // ── 版式 ──

    @Test
    fun `every cell is either a pilot or a data cell`() {
        val all = (DotCodeLayout.pilots + DotCodeLayout.dataCells).sorted()
        assertEquals(DotCodeLayout.cellX.indices.toList(), all)
    }

    @Test
    fun `pilots use every colour about equally`() {
        val counts = DotCodeLayout.pilotColors.toList().groupingBy { it }.eachCount().values
        assertEquals(DotCodeLayout.COLORS, counts.size)
        assertTrue(counts.max() - counts.min() <= 1)
    }

    @Test
    fun `border dots do not touch each other or the data dots`() {
        val layout = DotCodeLayout
        val n = layout.borderX.size
        for (i in 0 until n) {
            val j = (i + 1) % n
            assertTrue(hypot(layout.borderX[i] - layout.borderX[j], layout.borderY[i] - layout.borderY[j]) >= 2 * DotCodeLayout.BORDER_DOT_RADIUS)
            for (cell in layout.cellX.indices) {
                val d = hypot(layout.borderX[i] - layout.centerX(cell), layout.borderY[i] - layout.centerY(cell))
                assertTrue("$i $cell $d", d >= DotCodeLayout.BORDER_DOT_RADIUS + DotCodeLayout.DOT_RADIUS)
            }
        }
    }

    // ── 编解码 ──

    @Test
    fun successiveWritesAndReadsKeepTheirOwnOutput() {
        val writer = DotCodeCodec.Writer()
        val reader = DotCodeCodec.Workspace()
        val sent = List(8) { frame(it) }
        val colors = sent.map { writer.encode(it) }
        val bytes = colors.map { DotCodeCodec.decode(it, reader) }
        for (i in sent.indices) {
            assertArrayEquals(DotCodeCodec.encode(sent[i]), colors[i])
            assertArrayEquals(sent[i], bytes[i])
        }
    }

    @Test
    fun `colours decode back to the same bytes`() {
        val bytes = frame(1)
        assertArrayEquals(bytes, DotCodeCodec.decode(DotCodeCodec.encode(bytes)))
    }

    @Test
    fun `a transfer frame of zeros still looks colourful and survives`() {
        val transfer = TransferFrame(7, 1, 20, 0, ByteArray(DotCodeCodec.frameBytes - TransferFrame.HEADER_BYTES))
        val colors = DotCodeCodec.encode(transfer.toBytes())
        val counts = colors.toList().groupingBy { it }.eachCount().values
        assertTrue(counts.min() > colors.size / 12)
        assertEquals(transfer.header, TransferFrame.parse(DotCodeCodec.decode(colors)!!)!!.header)
    }

    @Test
    fun `wrong symbols are corrected up to half the parity`() {
        val bytes = frame(2)
        val limit = DotCodeCodec.paritySymbols / 2
        fun damaged(count: Int) = DotCodeCodec.encode(bytes).also { colors ->
            for (s in 0 until count) {
                val cell = DotCodeLayout.dataCells[4 * s * 3]
                colors[cell] = ((colors[cell] + 1) % DotCodeLayout.COLORS).toByte()
            }
        }
        assertArrayEquals(bytes, DotCodeCodec.decode(damaged(limit)))
        assertNull(DotCodeCodec.decode(damaged(limit + 1)))
    }

    // ── 拍下来再读 ──

    @Test
    fun `reads a hand held shot in every orientation`() {
        val reader = DotCodeReader()
        for (turn in 0 until 4) {
            val bytes = frame(10 + turn)
            val shot = handheld.copy(roll = handheld.roll + 90f * turn).shoot(DotCodeCodec.encode(bytes), seed = turn)
            assertArrayEquals("turn $turn ${reader.stage}", bytes, reader.read(shot))
        }
    }

    @Test
    fun `reads with a covered corner`() {
        val bytes = frame(20)
        assertArrayEquals(bytes, DotCodeReader().read(handheld.copy(glare = 0f, cover = 0.2f).shoot(DotCodeCodec.encode(bytes))))
    }

    @Test
    fun `reads under a strong colour cast`() {
        val bytes = frame(21)
        assertArrayEquals(bytes, DotCodeReader().read(handheld.copy(gains = listOf(1.1f, 0.8f, 0.3f)).shoot(DotCodeCodec.encode(bytes))))
    }

    @Test
    fun `half of one frame and half of the next reads as nothing`() {
        val reader = DotCodeReader()
        assertNull(reader.read(handheld.copy(tear = 0.5f).shoot(DotCodeCodec.encode(frame(22)), DotCodeCodec.encode(frame(23)))))
        assertEquals(DotCodeStage.UNREADABLE, reader.stage)
    }

    @Test
    fun `a page without a code reads as nothing`() {
        val reader = DotCodeReader()
        assertNull(reader.read(handheld.shootEmpty()))
        assertEquals(DotCodeStage.NO_BORDER, reader.stage)
    }

    @Test
    fun `a whole file goes through with some frames lost`() {
        val content = TransferContent.File("a.bin", Random(5).nextBytes(6_000))
        val encoder = FountainEncoder(TransferContainer.pack(content)!!, DotCodeCodec.frameBytes - TransferFrame.HEADER_BYTES, 99)
        val reader = DotCodeReader()
        val session = ReceiveSession()
        var progress = session.tick(0)
        var seq = 1L
        while (progress.phase != ReceivePhase.SOLVING && seq < 20) {
            val torn = seq == 3L
            val shot = handheld.copy(tear = if (torn) 0.5f else 1f)
                .shoot(DotCodeCodec.encode(encoder.frame(seq).toBytes()), DotCodeCodec.encode(encoder.frame(seq + 1).toBytes()), seq.toInt())
            val read = reader.read(shot)?.let(TransferFrame::parse)
            if (read != null) progress = session.offer(read, seq * 66)
            seq++
        }
        val received = session.finish(seq * 66).content
        assertNotNull(received)
        assertArrayEquals(content.data, (received as TransferContent.File).data)
    }

    @Test
    fun `one reader follows a code that drifts, jumps and changes size`() {
        val reader = DotCodeReader()
        val shots = listOf(
            handheld,
            handheld.copy(shiftX = 0.004f, roll = 7.5f),
            handheld.copy(shiftX = 0.05f, roll = 10f),
            handheld.copy(roll = 100f, fill = 0.62f),
            handheld.copy(tiltY = 22f, fill = 0.75f),
        )
        shots.forEachIndexed { i, camera ->
            assertArrayEquals("shot $i", frame(i), reader.read(camera.shoot(DotCodeCodec.encode(frame(i)), seed = i)))
        }
    }

    @Test
    fun `a frame torn between two codes is dropped and the next one still reads`() {
        val reader = DotCodeReader()
        val (a, b) = DotCodeCodec.encode(frame(1)) to DotCodeCodec.encode(frame(2))
        assertArrayEquals(frame(1), reader.read(handheld.shoot(a)))
        assertNull(reader.read(handheld.copy(tear = 0.5f).shoot(a, b)))
        assertEquals(DotCodeStage.UNREADABLE, reader.stage)
        assertArrayEquals(frame(2), reader.read(handheld.shoot(b)))
    }

    @Test
    fun `a border dot covered by pure black does not spoil the frame`() {
        val camera = DotCodeTestCamera()
        val bytes = frame(30)
        val shot = camera.shoot(DotCodeCodec.encode(bytes))
        val scale = camera.height * camera.fill / (2 * DotCodeLayout.HALF)
        val cx = camera.width / 2f + DotCodeLayout.borderX[6] * scale
        val cy = camera.height / 2f + DotCodeLayout.borderY[6] * scale
        for (y in 0 until camera.height) for (x in 0 until camera.width) {
            if (hypot(x - cx, y - cy) < 3 * scale) shot.y.buffer.put(y * shot.y.rowStride + x, 0)
        }
        assertArrayEquals(bytes, DotCodeReader().read(shot))
    }
}
