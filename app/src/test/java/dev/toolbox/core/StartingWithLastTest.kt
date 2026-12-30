package dev.toolbox.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartingWithLastTest {
    private val source = MutableSharedFlow<Int>()

    @Test
    fun `the first collection starts with nothing`() = runTest {
        assertEquals(listOf(null, 1), flowOf(1).startingWithLast().toList())
    }

    @Test
    fun `coming back starts with the reading left behind`() = runTest {
        val readings = source.startingWithLast()
        val seen = mutableListOf<Int?>()
        val first = launch { readings.collect { seen += it } }
        runCurrent()
        source.emit(1)
        source.emit(2)
        runCurrent()
        first.cancel()
        seen.clear()

        val second = launch { readings.collect { seen += it } }
        runCurrent()
        assertEquals(listOf<Int?>(2), seen)
        source.emit(3)
        runCurrent()
        assertEquals(listOf<Int?>(2, 3), seen)
        second.cancel()
    }

    @Test
    fun `what is known right away wins over the reading left behind`() = runTest {
        var blocked: Int? = null
        val readings = flowOf(1).startingWithLast { blocked }
        readings.toList()
        blocked = -1
        assertEquals(listOf(-1), readings.take(1).toList())
    }

    @Test
    fun `a source that is switched off leaves nothing behind`() = runTest {
        val on = MutableStateFlow(true)
        val readings = on.flatMapLatest { if (it) flowOf(1) else flowOf(null) }.startingWithLast()
        collectBriefly { readings.collect { } }
        on.value = false
        collectBriefly { readings.collect { } }
        assertEquals(listOf<Int?>(null), readings.take(1).toList())
    }

    private fun TestScope.collectBriefly(collect: suspend () -> Unit) {
        val job = launch { collect() }
        runCurrent()
        job.cancel()
    }
}
