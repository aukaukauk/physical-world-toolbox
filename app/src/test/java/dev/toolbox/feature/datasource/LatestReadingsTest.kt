package dev.toolbox.feature.datasource

import dev.toolbox.core.source.TestFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LatestReadingsTest {

    /** 虚拟时间里 20 ms 一帧，每 100 ms 刷新一次；时钟从 0 起。 */
    private fun <K, V : Any> TestScope.latest(
        slots: List<ReadingSlot<K, *, V>>,
        same: (K, V, V) -> Boolean = { _, old, new -> old == new },
    ): Flow<Map<K, V>> = latestReadings(slots, TestFrameClock(testScheduler, periodMillis = 20), { testScheduler.currentTime * 1_000_000L }, same)

    /** 收着，记下每一份在第几毫秒发出。 */
    private fun <K, V : Any> TestScope.record(flow: Flow<Map<K, V>>): MutableList<Pair<Long, Map<K, V>>> {
        val out = mutableListOf<Pair<Long, Map<K, V>>>()
        backgroundScope.launch { flow.collect { out += testScheduler.currentTime to it } }
        runCurrent()
        return out
    }

    private fun <T> source() = MutableSharedFlow<T>(extraBufferCapacity = 64)

    private fun TestScope.after(millis: Long, act: () -> Unit) {
        advanceTimeBy(millis)
        act()
        runCurrent()
    }

    @Test
    fun `starts empty, shows the first reading at once and gathers the ones right behind it`() = runTest {
        val a = source<Int>()
        val b = source<Int>()
        val out = record(latest(listOf(ReadingSlot("a", a) { "a$it" }, ReadingSlot("b", b) { "b$it" })))
        assertEquals(listOf(0L to emptyMap<String, String>()), out)
        after(30) { a.tryEmit(1) }
        assertEquals(30L to mapOf("a" to "a1"), out.last())
        after(10) { b.tryEmit(2) }
        after(10) { a.tryEmit(3) }
        assertEquals(2, out.size)
        advanceTimeBy(100)
        assertEquals(listOf(100L to mapOf("a" to "a3", "b" to "b2")), out.drop(2))
    }

    @Test
    fun `refreshes ten times a second at most, converts only what is shown and never loses the last reading`() = runTest {
        val sources = List(20) { source<Int>() }
        var converted = 0
        val out = record(latest(sources.mapIndexed { i, s -> ReadingSlot(i, s) { converted++; it } }))
        // 二十路，每 5 ms 各来一条，共一秒
        repeat(200) { n -> after(5) { sources.forEach { it.tryEmit(n) } } }
        advanceTimeBy(200)
        val gaps = out.map { it.first }.zipWithNext { a, b -> b - a }
        assertTrue("got ${out.size}", out.size in 11..14)
        assertTrue("gaps $gaps", gaps.drop(2).all { it >= 90 })
        assertEquals(20 * (out.size - 1), converted)
        assertTrue(out.last().second.values.all { it == 199 })
        // 之后没有新读数就不再发
        val size = out.size
        advanceTimeBy(1_000)
        assertEquals(size, out.size)
    }

    @Test
    fun `nothing is sent while every reading still looks the same`() = runTest {
        val a = source<Int>()
        val out = record(latest(listOf(ReadingSlot("a", a) { it / 100 })))
        repeat(50) { n -> after(20) { a.tryEmit(500 + n) } }
        assertEquals(listOf(emptyMap<String, Int>(), mapOf("a" to 5)), out.map { it.second })
        after(20) { a.tryEmit(600) }
        advanceTimeBy(100)
        assertEquals(mapOf("a" to 6), out.last().second)
    }

    @Test
    fun `a source that loses its reading drops out, by a null or by a reading that shows nothing`() = runTest {
        val a = source<Float?>()
        val b = source<Float>()
        val out = record(latest(listOf(ReadingSlot("a", a) { it }, ReadingSlot("b", b) { v -> v.takeIf { it > 0f } })))
        after(10) { a.tryEmit(1f); b.tryEmit(2f) }
        assertEquals(mapOf("a" to 1f, "b" to 2f), out.last().second)
        after(200) { a.tryEmit(null) }
        assertEquals(mapOf("b" to 2f), out.last().second)
        after(200) { b.tryEmit(-1f) }
        assertEquals(emptyMap<String, Float>(), out.last().second)
        after(200) { a.tryEmit(3f) }
        assertEquals(mapOf("a" to 3f), out.last().second)
    }

    @Test
    fun `an unchanged source keeps handing out the same object`() = runTest {
        val a = source<FloatArray>()
        val b = source<FloatArray>()
        val slots = listOf(ReadingSlot("a", a) { it }, ReadingSlot("b", b) { it })
        val out = record(latest<String, FloatArray>(slots) { _, old, new -> old.contentEquals(new) })
        after(10) { a.tryEmit(floatArrayOf(1f, 2f)); b.tryEmit(floatArrayOf(3f)) }
        val before = out.last().second
        after(200) { a.tryEmit(floatArrayOf(1f, 2f)); b.tryEmit(floatArrayOf(4f)) }
        val now = out.last().second
        assertSame(before["a"], now["a"])
        assertNotSame(before["b"], now["b"])
        assertEquals(4f, now.getValue("b").single(), 0f)
    }

    @Test
    fun `one queued wakeup delivers the final value from every source including removals`() = runTest {
        val cells = List(48) { source<Int?>() }
        val out = record(latest(cells.mapIndexed { i, source -> ReadingSlot(i, source) { it } }))
        after(10) { cells.forEach { check(it.tryEmit(-1)) } }
        after(10) {
            cells.forEachIndexed { i, flow ->
                repeat(50) { check(flow.tryEmit(i * 100 + it)) }
                if (i % 3 == 0) check(flow.tryEmit(null))
            }
        }
        after(255) { }
        assertEquals(cells.indices.filter { it % 3 != 0 }.associateWith { it * 100 + 49 }, out.last().second)
        assertEquals(3, out.size)
    }

    @Test
    fun `ends when every source has ended`() = runTest {
        val none = emptyList<ReadingSlot<String, Int, Int>>()
        assertEquals(listOf(emptyMap<String, Int>()), latest(none).toList())
        val one = listOf(ReadingSlot("a", flowOf(1, 2, 3)) { it })
        assertEquals(mapOf("a" to 3), latest(one).toList().last())
    }
}
