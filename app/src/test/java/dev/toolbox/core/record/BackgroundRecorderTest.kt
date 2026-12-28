package dev.toolbox.core.record

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.SourceGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackgroundRecorderTest {
    @get:Rule val temp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val foreground = MutableStateFlow(true)
    private val gate = SourceGate(foreground, scope)
    private val store by lazy { RecordStore(temp.newFolder()) }
    private val recorder by lazy { BackgroundRecorder({ store }, scope, LiveRecordings(gate), System::nanoTime) }

    @After fun stop() = scope.cancel()

    private fun plan(
        vararg sources: RecordedSource,
        interval: Long = 0,
        duration: Long? = null,
    ) = BackgroundPlan(
        "光线、气压计", sources.toList(), sources.flatMapIndexed { i, s -> s.columns.map { it.copy(key = "s${i}_${it.key}") } }, interval, duration, false,
    )

    private fun source(id: DataSourceId, rows: Flow<SourceRow>, onChange: Boolean = false, lost: Flow<Unit> = emptyFlow()) =
        RecordedSource(id.key, listOf(RecordColumn("v", id.name, "u")), rows, onChange, lost = lost)

    private suspend fun finished(): RecordMeta = withTimeout(10_000) {
        recorder.state.first { it == null }
        store.records.value.single()
    }

    private fun lines(meta: RecordMeta) = store.csvFile(meta.id).readText().trim().lines().drop(1)

    @Test fun oldReadingsCountOnlyForOnChangeSources() = runBlocking {
        val light = source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)
        val pressure = source(DataSourceId.PRESSURE, flowOf(SourceRow(1, doubleArrayOf(1000.0))))
        assertTrue(recorder.start(plan(light, pressure, duration = 300)))
        // 一次只录一条
        assertFalse(recorder.start(plan(light)))
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals("light,pressure".uppercase().split(','), SourceKeys.decode(meta.sourceKey).map { it.builtinId!!.name })
        val row = lines(meta).single().split(',')
        assertEquals(5.0, row[1].toDouble(), 0.0)
        assertEquals("", row[2])
    }

    @Test fun intervalWritesARowPerTickAndKeepsUnchangedValues() = runBlocking {
        val light = source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)
        assertTrue(recorder.start(plan(light, interval = 1_000, duration = 2_400)))
        val rows = lines(finished()).map { line -> line.split(',').map { it.toDouble() } }
        assertEquals(listOf(5.0, 5.0, 5.0), rows.map { it[1] })
        assertEquals(1.0, rows[2][0] - rows[1][0], 0.2)
    }

    @Test fun onlyRecordedSourcesStayOpenInTheBackground() = runBlocking {
        val lightGate = gate.of(DataSourceId.LIGHT.key)
        val other = gate.of(DataSourceId.PRESSURE.key)
        assertTrue(recorder.start(plan(source(DataSourceId.LIGHT, MutableSharedFlow()))))
        withTimeout(5_000) { recorder.state.first { it?.recordId != null } }
        foreground.value = false
        withTimeout(5_000) { other.first { !it } }
        assertTrue(lightGate.value)
        recorder.stop()
        finished()
        withTimeout(5_000) { lightGate.first { !it } }
        Unit
    }

    @Test fun losingEverySourceStopsAndSaves() = runBlocking {
        val mic = source(DataSourceId.MICROPHONE, MutableSharedFlow(), lost = flowOf(Unit))
        assertTrue(recorder.start(plan(mic)))
        assertEquals(RecordStatus.COMPLETE, finished().status)
        assertNull(recorder.state.value)
        // 停了还能再录
        assertTrue(recorder.start(plan(source(DataSourceId.LIGHT, MutableSharedFlow()), duration = 50)))
        withTimeout(5_000) { recorder.state.first { it == null } }
        assertEquals(2, store.records.value.size)
    }

    @Test fun mixerJoinsReadingsCloseInTimeAndNeverGoesBack() {
        val rows = mutableListOf<Pair<Long, List<Double>>>()
        val mixer = RowMixer(listOf(1, 2), listOf(LatestWindow(), LatestWindow())) { t, v -> rows += t to v.toList() }
        val ms = 1_000_000L
        mixer.add(0, 100 * ms, doubleArrayOf(1.0))
        mixer.add(1, 104 * ms, doubleArrayOf(2.0, 3.0))
        mixer.add(0, 111 * ms, doubleArrayOf(4.0))
        // 迟到的一条并进现在这一行
        mixer.add(1, 90 * ms, doubleArrayOf(5.0, 6.0))
        mixer.flush()
        mixer.flush()
        assertEquals(listOf(100 * ms to listOf(1.0, 2.0, 3.0), 111 * ms to listOf(4.0, 5.0, 6.0)), rows)
    }
}
