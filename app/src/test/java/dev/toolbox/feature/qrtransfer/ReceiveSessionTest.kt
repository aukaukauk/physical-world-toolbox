package dev.toolbox.feature.qrtransfer

import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ReceiveSessionTest {

    private val ms = 1_000_000L

    private fun encoder(content: TransferContent, density: Density = Density.MEDIUM, sessionId: Int = 0x0101) =
        FountainEncoder(TransferContainer.pack(content)!!, density.blockSize, sessionId)

    /** 经过字节往返，和相机读出来的一样。 */
    private fun wire(frame: TransferFrame) = TransferFrame.parse(frame.toBytes())!!

    @Test
    fun `a 200 KB file survives twenty percent loss end to end`() {
        val data = Random(200).nextBytes(200_000)
        val enc = encoder(TransferContent.File("data.bin", data))
        val session = ReceiveSession()
        val drop = Random(20)
        var seq = 0L
        var now = 0L
        var progress = session.current
        while (progress.phase == ReceivePhase.WAITING || progress.phase == ReceivePhase.RECEIVING) {
            if (drop.nextDouble() >= 0.2) progress = session.offer(wire(enc.frame(seq)), now)
            seq++
            now += 125 * ms
            assertTrue("seq $seq", seq < enc.k * 2)
        }
        assertEquals(ReceivePhase.SOLVING, progress.phase)
        assertEquals(enc.k, progress.rank)
        val done = session.finish(now)
        assertEquals(ReceivePhase.DONE, done.phase)
        val file = done.content as TransferContent.File
        assertEquals("data.bin", file.name)
        assertArrayEquals(data, file.data)
        assertEquals(100, done.percent)
        assertNull(done.bytesPerSecond)
        assertFalse(done.stalled)
    }

    @Test
    fun `text arrives as text`() {
        val enc = encoder(TransferContent.Text("一段文字"))
        val session = ReceiveSession()
        val progress = session.offer(wire(enc.frame(0)), 0)
        assertEquals(1, enc.k)
        assertEquals(ReceivePhase.SOLVING, progress.phase)
        assertEquals(TransferContent.Text("一段文字"), session.finish(0).content)
    }

    @Test
    fun `a corrupted stream fails the check`() {
        // 发送端声明的长度对，但数据不是一个合法的容器
        val enc = FountainEncoder(ByteArray(100) { 7 }, Density.SMALL.blockSize, 5)
        val session = ReceiveSession()
        session.offer(wire(enc.frame(0)), 0)
        val failed = session.finish(0)
        assertEquals(ReceivePhase.FAILED, failed.phase)
        assertNull(failed.content)
        // 结束后再来的帧不再改变结果
        assertEquals(ReceivePhase.FAILED, session.offer(wire(enc.frame(1)), 1).phase)
    }

    @Test
    fun `the same frame read twice counts as a duplicate`() {
        val enc = encoder(TransferContent.File("a", ByteArray(5_000)))
        val session = ReceiveSession()
        session.offer(wire(enc.frame(0)), 0)
        val p = session.offer(wire(enc.frame(0)), 30 * ms)
        assertEquals(1, p.useful)
        assertEquals(1, p.duplicate)
        assertEquals(1, p.rank)
        assertEquals(ReceivePhase.RECEIVING, p.phase)
    }

    @Test
    fun `stray frames from another transfer are counted and ignored`() {
        val mine = encoder(TransferContent.File("a", ByteArray(5_000)), sessionId = 1)
        val other = encoder(TransferContent.File("b", ByteArray(5_000)), sessionId = 2)
        val session = ReceiveSession()
        session.offer(wire(mine.frame(0)), 0)
        session.offer(wire(other.frame(0)), 10 * ms)
        session.offer(wire(mine.frame(1)), 20 * ms)
        session.offer(wire(other.frame(1)), 30 * ms)
        val p = session.offer(wire(mine.frame(2)), 40 * ms)
        assertEquals(2, p.foreign)
        assertEquals(3, p.rank)
        assertFalse(p.switched)
    }

    @Test
    fun `three frames in a row from a new transfer switch over`() {
        val mine = encoder(TransferContent.File("a", ByteArray(5_000)), sessionId = 1)
        val other = encoder(TransferContent.File("b", ByteArray(8_000)), sessionId = 2)
        val session = ReceiveSession()
        session.offer(wire(mine.frame(0)), 0)
        session.offer(wire(mine.frame(1)), 10 * ms)
        session.offer(wire(other.frame(0)), 20 * ms)
        val second = session.offer(wire(other.frame(1)), 30 * ms)
        assertFalse(second.switched)
        assertEquals(mine.k, second.k)
        val switched = session.offer(wire(other.frame(2)), 40 * ms)
        assertTrue(switched.switched)
        assertEquals(other.k, switched.k)
        // 攒下的三帧都算进了新的一次
        assertEquals(3, switched.rank)
        assertEquals(0, switched.foreign)
        assertEquals(ReceivePhase.RECEIVING, switched.phase)
    }

    @Test
    fun `one frame of a new transfer read three times does not switch over`() {
        val mine = encoder(TransferContent.File("a", ByteArray(5_000)), sessionId = 1)
        val other = encoder(TransferContent.File("b", ByteArray(8_000)), sessionId = 2)
        val session = ReceiveSession()
        session.offer(wire(mine.frame(0)), 0)
        session.offer(wire(mine.frame(1)), 10 * ms)
        // 镜头扫过旁边那块屏幕：同一个码被连读三次
        var p = session.current
        for (i in 0 until 3) p = session.offer(wire(other.frame(5)), (20 + 10 * i) * ms)
        assertFalse(p.switched)
        assertEquals(mine.k, p.k)
        assertEquals(2, p.rank)
        assertEquals(3, p.foreign)
        // 再读到两个不同的帧，凑够三帧才改跟
        session.offer(wire(other.frame(6)), 50 * ms)
        assertFalse(session.current.switched)
        p = session.offer(wire(other.frame(7)), 60 * ms)
        assertTrue(p.switched)
        assertEquals(other.k, p.k)
        assertEquals(3, p.rank)
    }

    @Test
    fun `a frame from the current transfer breaks a run of new ones`() {
        val mine = encoder(TransferContent.File("a", ByteArray(5_000)), sessionId = 1)
        val other = encoder(TransferContent.File("b", ByteArray(8_000)), sessionId = 2)
        val session = ReceiveSession()
        session.offer(wire(mine.frame(0)), 0)
        session.offer(wire(other.frame(0)), 10 * ms)
        session.offer(wire(other.frame(1)), 20 * ms)
        session.offer(wire(mine.frame(1)), 30 * ms)
        val p = session.offer(wire(other.frame(2)), 40 * ms)
        assertFalse(p.switched)
        assertEquals(mine.k, p.k)
        assertEquals(3, p.foreign)
    }

    @Test
    fun `rate and remaining time come from the last three seconds`() {
        val enc = encoder(TransferContent.File("a", ByteArray(100 * Density.MEDIUM.blockSize - 200)))
        assertEquals(100, enc.k)
        val session = ReceiveSession()
        var p = session.current
        for (i in 0 until 30) p = session.offer(wire(enc.frame(i.toLong())), i * 100 * ms)
        assertEquals(30, p.rank)
        assertEquals(30, p.percent)
        assertEquals(10.0 * Density.MEDIUM.blockSize, p.bytesPerSecond!!, 1e-9)
        assertEquals(7.0, p.remainingSeconds!!, 1e-9)
        // 一秒后最早的十帧移出窗口
        p = session.tick(3_900 * ms)
        assertEquals(20.0 / 3 * Density.MEDIUM.blockSize, p.bytesPerSecond!!, 1e-6)
        assertEquals(70 / (20.0 / 3), p.remainingSeconds!!, 1e-9)
    }

    @Test
    fun `no rate before any useful frame`() {
        val p = ReceiveSession().tick(0)
        assertEquals(ReceivePhase.WAITING, p.phase)
        assertNull(p.bytesPerSecond)
        assertNull(p.remainingSeconds)
        assertNull(p.percent)
        assertFalse(p.anyFrame)
    }

    @Test
    fun `five seconds without a code is a stall`() {
        val session = ReceiveSession()
        var t = 0L
        while (t < 4_900 * ms) {
            assertFalse(session.tick(t).stalled)
            t += 100 * ms
        }
        assertTrue(session.tick(5_000 * ms).stalled)
        // 认出一帧就不算了
        val enc = encoder(TransferContent.File("a", ByteArray(5_000)))
        assertFalse(session.offer(wire(enc.frame(0)), 5_050 * ms).stalled)
        // 之后又是五秒什么都没认出
        t = 5_100 * ms
        while (t < 10_000 * ms) {
            assertFalse(session.tick(t).stalled)
            t += 100 * ms
        }
        assertTrue(session.tick(10_050 * ms).stalled)
    }

    @Test
    fun `a gap in calls restarts the stall clock`() {
        val session = ReceiveSession()
        session.tick(0)
        // 相机关了十秒又开：不马上提示
        assertFalse(session.tick(10_000 * ms).stalled)
        assertFalse(session.tick(14_000 * ms).stalled)
    }

    @Test
    fun `haptics confirm on done and reject on failure only`() {
        assertEquals(HapticKind.CONFIRM, receiveHaptic(ReceivePhase.SOLVING, ReceivePhase.DONE))
        assertEquals(HapticKind.REJECT, receiveHaptic(ReceivePhase.SOLVING, ReceivePhase.FAILED))
        assertNull(receiveHaptic(ReceivePhase.WAITING, ReceivePhase.RECEIVING))
        assertNull(receiveHaptic(ReceivePhase.DONE, ReceivePhase.WAITING))
        assertNull(receiveHaptic(ReceivePhase.DONE, ReceivePhase.DONE))
    }
}
