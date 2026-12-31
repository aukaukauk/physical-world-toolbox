package dev.toolbox.core.record

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.SourceGate
import java.io.IOException
import dev.toolbox.feature.records.CsvPreviewReader
import dev.toolbox.feature.records.RecordChart
import dev.toolbox.feature.records.TimeWindow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    private val live = LiveRecordings(gate)
    private val store by lazy { RecordStore(temp.newFolder(), System::currentTimeMillis, RecordingLimits(flushMillis = 10)) }

    /** 建不了文件时换成 true。 */
    @Volatile private var full = false
    private var timing = LossTiming()
    private val recorder by lazy {
        BackgroundRecorder({ if (full) throw IOException("存储满了") else store }, scope, live, ::now, timing = timing)
    }

    /** 进程被冻结过多久（纳秒）：钟走了，协程没有动。 */
    private val frozen = AtomicLong()
    private fun now() = System.nanoTime() + frozen.get()

    @After fun stop() = scope.cancel()

    private fun plan(
        vararg sources: RecordedSource,
        interval: Long = 0,
        duration: Long? = null,
    ) = BackgroundPlan(
        "光线、气压计", sources.toList(), sources.flatMapIndexed { i, s -> s.columns.map { it.copy(key = "s${i}_${it.key}") } }, interval, duration, false,
    )

    private fun source(
        id: DataSourceId,
        rows: Flow<SourceRow>,
        onChange: Boolean = false,
        steady: Boolean = false,
        lost: Flow<Boolean> = emptyFlow(),
        reopen: () -> Unit = {},
    ) = RecordedSource(id.key, listOf(RecordColumn("v", id.name, "u")), rows, onChange, steady, lost = lost, reopen = reopen)

    /** 一直在报的数据源：每 [everyMillis] 一条。 */
    private fun steady(value: Double, everyMillis: Long = 5): Flow<SourceRow> = flow {
        while (true) {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(value)))
            delay(everyMillis)
        }
    }

    private suspend fun start(plan: BackgroundPlan) = assertEquals(BackgroundStart.STARTED, withTimeout(10_000) { recorder.start(plan) })

    private suspend fun finished(): RecordMeta = withTimeout(10_000) {
        recorder.state.first { it == null }
        store.records.value.single()
    }

    /** 等到再多写下 [more] 行。 */
    private suspend fun rows(more: Long) {
        val now = store.records.value.first().rowCount
        withTimeout(10_000) { store.records.first { it.first().rowCount >= now + more } }
    }

    private fun lines(meta: RecordMeta) = store.csvFile(meta.id).readText().trim().lines().drop(1)

    /** 第 [column] 列从头到尾依次是什么，连着一样的只算一个。 */
    private fun phases(meta: RecordMeta, column: Int) = lines(meta).map { it.split(',')[column] }.fold(listOf<String>()) { all, v -> if (all.lastOrNull() == v) all else all + v }

    @Test fun oldReadingsCountOnlyForOnChangeSources() = runBlocking {
        val light = source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)
        val pressure = source(DataSourceId.PRESSURE, flowOf(SourceRow(1, doubleArrayOf(1000.0))))
        start(plan(light, pressure, duration = 300))
        // 一次只录一条
        assertEquals(BackgroundStart.BUSY, recorder.start(plan(light)))
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals("light,pressure".uppercase().split(','), SourceKeys.decode(meta.sourceKey).map { it.builtinId!!.name })
        val row = lines(meta).single().split(',')
        assertEquals(5.0, row[1].toDouble(), 0.0)
        assertEquals("", row[2])
    }

    @Test fun toolsAreNamedAndEverythingTheyReadStaysOpen() = runBlocking {
        val columns = listOf(RecordColumn("v", "速度", "m/s"))
        val speed = RecordedSource(DataSourceId.GNSS.key, columns, steady(1.0), tool = ToolId.SPEEDOMETER, others = setOf(DataSourceId.PRESSURE.key))
        val both = plan(speed, source(DataSourceId.LIGHT, steady(5.0)), duration = 100)
        assertEquals(setOf(DataSourceId.GNSS.key, DataSourceId.PRESSURE.key, DataSourceId.LIGHT.key), both.keys)
        start(both)
        val meta = finished()
        assertNull(meta.tool)
        assertEquals("GNSS@SPEEDOMETER,LIGHT", meta.sourceKey)
        assertEquals(listOf(DataSourceId.GNSS.key, DataSourceId.LIGHT.key), SourceKeys.decode(meta.sourceKey))
        assertEquals(listOf(ToolId.SPEEDOMETER, null), SourceKeys.tools(meta.sourceKey))
        // 以前的记录、认不出的工具名
        assertEquals(listOf(null, null), SourceKeys.tools("LIGHT,GNSS@REMOVED_TOOL"))
        assertEquals(2, SourceKeys.decode("LIGHT,GNSS@REMOVED_TOOL").size)
    }

    @Test fun oneToolAloneCountsAsRecordedByThatTool() = runBlocking {
        start(plan(RecordedSource(DataSourceId.LIGHT.key, listOf(RecordColumn("v", "照度", "lx")), steady(5.0), tool = ToolId.LIGHT_METER), duration = 100))
        assertEquals(ToolId.LIGHT_METER, finished().tool)
    }

    @Test fun intervalWritesARowPerTickAndKeepsUnchangedValues() = runBlocking {
        val light = source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)
        start(plan(light, interval = 1_000, duration = 2_900))
        val rows = lines(finished()).map { line -> line.split(',').map { it.toDouble() } }
        assertEquals(listOf(5.0, 5.0, 5.0), rows.map { it[1] })
        // 从第一行起一样长
        assertEquals(1.0, rows[1][0] - rows[0][0], 0.2)
        assertEquals(1.0, rows[2][0] - rows[1][0], 0.2)
    }

    @Test fun theFirstRowWaitsUntilEverySourceHasReported() = runBlocking {
        val light = source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)
        // 一秒一条的气压，第一条来得晚
        val pressure = source(DataSourceId.PRESSURE, flow {
            delay(900)
            emitAll(steady(1000.0, everyMillis = 1_000))
        })
        start(plan(light, pressure, interval = 60_000, duration = 1_500))
        val row = lines(finished()).single().split(',').map { it.toDouble() }
        assertEquals(listOf(5.0, 1000.0), row.drop(1))
        assertTrue("第一行在 ${row[0]} 秒", row[0] in 0.89..1.45)
    }

    @Test fun theFirstRowDoesNotWaitForASourceThatNeverReports() = runBlocking {
        timing = LossTiming(confirmMillis = 700)
        val light = source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)
        start(plan(light, source(DataSourceId.PRESSURE, MutableSharedFlow()), interval = 60_000, duration = 1_500))
        val row = lines(finished()).single().split(',')
        assertTrue("第一行在 ${row[0]} 秒", row[0].toDouble() in 0.69..1.45)
        assertEquals(listOf("5", ""), row.drop(1))
    }

    @Test fun aFailureLeftOverFromLastTimeDoesNotStopTheRecording() = runBlocking {
        timing = LossTiming(retryMillis = listOf(400), confirmMillis = 400, giveUpMillis = 0)
        val mic = source(DataSourceId.MICROPHONE, steady(-20.0), lost = flow {
            // 上次用完留下的「断了」，打开以后才更新
            emit(true)
            delay(50)
            emit(false)
            awaitCancellation()
        })
        start(plan(mic, duration = 900))
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals(emptyList<RecordGap>(), meta.gaps)
    }

    @Test fun aLostSourceLeavesBlanksUntilItIsReopened() = runBlocking {
        timing = LossTiming(retryMillis = listOf(20, 40, 300), confirmMillis = 60)
        val lost = MutableStateFlow(false)
        val readings = MutableSharedFlow<SourceRow>(replay = 1).also { it.tryEmit(SourceRow(1, doubleArrayOf(5.0))) }
        val tries = AtomicInteger()
        val light = source(DataSourceId.LIGHT, readings, onChange = true, lost = lost) {
            // 第三次才打得开
            if (tries.incrementAndGet() == 3) {
                readings.tryEmit(SourceRow(System.nanoTime(), doubleArrayOf(7.0)))
                lost.value = false
            }
        }
        start(plan(light, source(DataSourceId.PRESSURE, steady(1000.0)), interval = 20))
        rows(3)
        lost.value = true
        withTimeout(10_000) { lost.first { !it } }
        rows(3)
        recorder.stop()
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        // 断开的那一段空着，不照写旧值；气压照录
        assertEquals(listOf("5", "", "7"), phases(meta, 1))
        val gap = meta.gaps.single()
        assertEquals(0, gap.source)
        val length = gap.toMillis!! - gap.fromMillis
        assertTrue("断了 $length 毫秒", length >= 300)
        // 重新打开应用也还在
        assertEquals(meta.gaps, RecordStore(store.csvFile(meta.id).parentFile!!.parentFile!!).records.value.single().gaps)
    }

    @Test fun aSourceIsReopenedWithoutSubscribingAgain() = runBlocking {
        timing = LossTiming(retryMillis = listOf(50), confirmMillis = 5_000)
        val lost = MutableStateFlow(true)
        val subscriptions = AtomicInteger()
        val gyroscope = source(DataSourceId.GYROSCOPE, lost = lost, rows = flow {
            subscriptions.incrementAndGet()
            lost.first { !it }
            emitAll(steady(1.0))
        }) { lost.value = false }
        start(plan(gyroscope))
        withTimeout(10_000) { store.records.first { it.single().rowCount >= 3 } }
        recorder.stop()
        val meta = finished()
        assertEquals(1, subscriptions.get())
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals(emptyList<RecordGap>(), meta.gaps)
    }

    @Test fun openingWithoutAReadingDoesNotCountAsBack() = runBlocking {
        timing = LossTiming(retryMillis = listOf(20, 40), confirmMillis = 60, giveUpMillis = 1_000)
        val lost = MutableStateFlow(false)
        val opened = AtomicInteger()
        val mic = source(DataSourceId.MICROPHONE, flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
            lost.value = true
            awaitCancellation()
        }, lost = lost) {
            // 每次都打得开，一读就出错
            opened.incrementAndGet()
            scope.launch {
                lost.value = false
                delay(10)
                lost.value = true
            }
        }
        start(plan(mic))
        val meta = finished()
        assertEquals(RecordStatus.SOURCE_LOST, meta.status)
        assertTrue("打开了 $opened 次", opened.get() >= 4)
        // 从头到尾是同一次断开
        assertNull(meta.gaps.single().toMillis)
    }

    /**
     * 重开得了、却再没有一条读数的，也算断：不能显示着「录制中」空录一夜。
     * 断开前的最后一条常常晚一点才处理到，不能当成重开以后来的。
     */
    @Test fun openingAndThenStayingSilentIsStillALoss() = runBlocking {
        timing = LossTiming(retryMillis = listOf(400), confirmMillis = 200, giveUpMillis = 200)
        val lost = MutableStateFlow(false)
        val opened = AtomicInteger()
        val mic = source(DataSourceId.MICROPHONE, flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
            lost.value = true
            delay(10)
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-21.0)))
            awaitCancellation()
        }, lost = lost) {
            opened.incrementAndGet()
            lost.value = false
        }
        start(plan(mic))
        val meta = finished()
        assertEquals(RecordStatus.SOURCE_LOST, meta.status)
        assertTrue(opened.get() >= 1)
        assertNull(meta.gaps.single().toMillis)
    }

    /** 该一直来的没了动静，又没有报错（系统自己在重试）：也算断，从最后一条读数算起，来了新的就好了。 */
    @Test fun aSteadySourceThatFallsSilentIsLostEvenWithoutAnError() = runBlocking {
        timing = LossTiming(confirmMillis = 200)
        val mic = source(DataSourceId.MICROPHONE, steady = true, lost = flowOf(false), rows = flow {
            // 半秒以后才有第一行
            val until = System.nanoTime() + 800_000_000
            while (System.nanoTime() < until) {
                emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
                delay(5)
            }
            delay(600)
            emitAll(steady(-30.0))
        })
        start(plan(mic, source(DataSourceId.PRESSURE, steady(1000.0)), interval = 20))
        withTimeout(10_000) { store.records.first { it.single().gaps.singleOrNull()?.toMillis != null } }
        rows(3)
        recorder.stop()
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals(listOf("-20", "", "-30"), phases(meta, 1))
        val gap = meta.gaps.single()
        val lastRow = lines(meta).last { it.split(',')[1] == "-20" }.split(',')[0].toDouble() * 1000
        assertTrue("最后一行在 $lastRow 毫秒，断在 ${gap.fromMillis}", gap.fromMillis in (lastRow - 150).toLong()..(lastRow + 1).toLong())
        val length = gap.toMillis!! - gap.fromMillis
        assertTrue("断了 $length 毫秒", length >= 550)
    }

    /** 进程被冻结几分钟再醒来：哪个数据源先来读数都一样，这一段每条曲线都断开，不拿冻结前的读数当现在的。 */
    @Test fun aFrozenProcessLeavesAGapInEverySource() = runBlocking {
        for (interval in listOf(20L, 0L)) {
            fun reading(value: Double) = flow {
                while (true) {
                    emit(SourceRow(now(), doubleArrayOf(value)))
                    delay(5)
                }
            }
            val light = MutableStateFlow(SourceRow(1, doubleArrayOf(5.0)))
            val plan = plan(
                source(DataSourceId.LIGHT, light, onChange = true),
                source(DataSourceId.GYROSCOPE, reading(1.0), steady = true),
                source(DataSourceId.PRESSURE, reading(1000.0), steady = true),
                interval = interval,
            )
            start(plan)
            val id = recorder.state.value!!.recordId
            suspend fun written(rows: Long) = withTimeout(10_000) { store.records.first { all -> all.single { it.id == id }.rowCount >= rows } }
            written(20)
            delay(1_200)
            frozen.addAndGet(400_000_000_000)
            written(store.records.value.single { it.id == id }.rowCount + 20)
            delay(1_200)
            recorder.stop()
            withTimeout(10_000) { recorder.state.first { it == null } }
            val meta = store.records.value.single { it.id == id }
            assertEquals(RecordStatus.COMPLETE, meta.status)
            assertEquals(setOf(0, 1, 2), meta.gaps.map { it.source }.toSet())
            assertTrue("${meta.gaps}", meta.gaps.all { it.toMillis!! - it.fromMillis > 395_000 })
            val preview = CsvPreviewReader.read(store.csvFile(id!!), meta.columns)
            for (choice in RecordChart.choices(meta.columns, SourceKeys.decode(meta.sourceKey), meta.gaps)) {
                val line = RecordChart.buffer(preview, choice, TimeWindow(0, RecordChart.totalMillis(preview)))
                val joined = (1 until line.size).any {
                    line.valueAt(0, it - 1).isFinite() && line.valueAt(0, it).isFinite() && line.timeAt(it) - line.timeAt(it - 1) > 10_000
                }
                assertFalse("隔 $interval 毫秒记一次，${choice.label} 连过去了", joined)
            }
        }
    }

    /** 报错来得晚：断开从最后一条读数算起，不从报错的时候算起。 */
    @Test fun aLateErrorCountsFromTheLastReading() = runBlocking {
        timing = LossTiming(retryMillis = listOf(60_000), confirmMillis = 400)
        val lost = MutableStateFlow(false)
        val quietSince = CompletableDeferred<Long>()
        val mic = source(DataSourceId.MICROPHONE, steady = true, lost = lost, rows = flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
            quietSince.complete(System.nanoTime())
            delay(300)
            lost.value = true
            awaitCancellation()
        })
        start(plan(mic, source(DataSourceId.PRESSURE, steady(1000.0)), interval = 20))
        val gap = withTimeout(10_000) { store.records.first { it.single().gaps.isNotEmpty() } }.single().gaps.single()
        val told = (System.nanoTime() - quietSince.await()) / 1_000_000
        recorder.stop()
        finished()
        assertTrue("断在 ${gap.fromMillis} 毫秒", gap.fromMillis < 200)
        assertTrue("$told 毫秒以后才说", told >= 400)
    }

    /** 有的要好几秒才出第一条读数：没报错就不算断。 */
    @Test fun aSteadySourceThatIsSlowToStartIsNotLost() = runBlocking {
        timing = LossTiming(confirmMillis = 60, giveUpMillis = 0)
        val gyroscope = source(DataSourceId.GYROSCOPE, steady = true, lost = flowOf(false), rows = flow {
            delay(400)
            emitAll(steady(1.0))
        })
        start(plan(gyroscope, duration = 800))
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals(emptyList<RecordGap>(), meta.gaps)
    }

    /** 断着的时候漏过来一条、之后又没有了：那一条算好了，后面要重新算断，全都断了照样会停。 */
    @Test fun aStragglingReadingDoesNotHideTheLoss() = runBlocking {
        timing = LossTiming(retryMillis = listOf(60_000), confirmMillis = 100, giveUpMillis = 1_000)
        val lost = MutableStateFlow(false)
        val straggler = CompletableDeferred<Unit>()
        val mic = source(DataSourceId.MICROPHONE, flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
            lost.value = true
            straggler.await()
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-30.0)))
            awaitCancellation()
        }, lost = lost)
        start(plan(mic))
        withTimeout(10_000) { store.records.first { it.single().gaps.isNotEmpty() } }
        straggler.complete(Unit)
        val meta = finished()
        assertEquals(RecordStatus.SOURCE_LOST, meta.status)
        assertEquals(2, meta.gaps.size)
        assertTrue("${meta.gaps}", meta.gaps[1].fromMillis >= meta.gaps[0].toMillis!!)
        assertNull(meta.gaps[1].toMillis)
    }

    /** 打得开、一读就断的，也是一档一档往后等，不跳档。 */
    @Test fun reopeningWaitsStepByStep() = runBlocking {
        timing = LossTiming(retryMillis = listOf(20, 200, 1_000), confirmMillis = 60, giveUpMillis = 60_000)
        val lost = MutableStateFlow(false)
        val opened = MutableStateFlow(emptyList<Long>())
        val mic = source(DataSourceId.MICROPHONE, flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
            lost.value = true
            awaitCancellation()
        }, lost = lost) {
            opened.value += System.nanoTime()
            scope.launch {
                lost.value = false
                delay(20)
                lost.value = true
            }
        }
        start(plan(mic))
        val times = withTimeout(10_000) { opened.first { it.size == 3 } }
        recorder.stop()
        finished()
        val waited = times.zipWithNext { a, b -> (b - a) / 1_000_000 }
        assertTrue("隔了 $waited 毫秒", waited[0] in 200L until 1_000L && waited[1] >= 1_000L)
    }

    @Test fun aLossIsNoticedEvenWhenTheNextRetryIsFarOff() = runBlocking {
        timing = LossTiming(retryMillis = listOf(60_000), confirmMillis = 100)
        val lost = MutableStateFlow(false)
        val readings = MutableSharedFlow<SourceRow>(replay = 1).also { it.tryEmit(SourceRow(1, doubleArrayOf(5.0))) }
        val light = source(DataSourceId.LIGHT, readings, onChange = true, lost = lost)
        start(plan(light, source(DataSourceId.PRESSURE, steady(1000.0)), interval = 20))
        rows(3)
        lost.value = true
        withTimeout(10_000) { store.records.first { it.single().gaps.isNotEmpty() } }
        rows(3)
        recorder.stop()
        val meta = finished()
        assertEquals(listOf("5", ""), phases(meta, 1))
        assertNull(meta.gaps.single().toMillis)
    }

    @Test fun anUnchangedValueIsWrittenAgainOnceItsSourceIsBack() = runBlocking {
        timing = LossTiming(retryMillis = listOf(80), confirmMillis = 20)
        val lost = MutableStateFlow(false)
        val readings = MutableSharedFlow<SourceRow>(replay = 1).also { it.tryEmit(SourceRow(1, doubleArrayOf(5.0))) }
        val light = source(DataSourceId.LIGHT, readings, onChange = true, lost = lost) {
            // 一打开，系统就补发最近一次变化，时间还是原来的
            readings.tryEmit(SourceRow(1, doubleArrayOf(5.0)))
            lost.value = false
        }
        start(plan(light))
        lost.value = true
        withTimeout(10_000) { store.records.first { it.single().gaps.singleOrNull()?.toMillis != null } }
        delay(50)
        recorder.stop()
        val meta = finished()
        val rows = lines(meta).map { line -> line.split(',').map { it.toDouble() } }
        assertEquals(listOf(5.0, 5.0), rows.map { it[1] })
        assertEquals(meta.gaps.single().toMillis!!.toDouble(), rows[1][0] * 1000, 1.0)
    }

    @Test fun readingsAfterTheLastRowAreWrittenWhenItStops() = runBlocking {
        val mic = source(DataSourceId.MICROPHONE, flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-50.0)))
            delay(900)
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-3.0)))
            awaitCancellation()
        })
        start(plan(mic, interval = 60_000, duration = 1_200))
        val rows = lines(finished()).map { line -> line.split(',').map { it.toDouble() } }
        assertEquals(listOf(-50.0, -3.0), rows.map { it[1] })
        assertTrue("最后一行在 ${rows[1][0]} 秒", rows[1][0] >= 1.19)
    }

    @Test fun readingsThatKeepComingOverruleALostState() = runBlocking {
        timing = LossTiming(retryMillis = listOf(200, 300), confirmMillis = 500, giveUpMillis = 0)
        start(plan(source(DataSourceId.GYROSCOPE, steady(1.0), lost = flowOf(true)), duration = 1_500))
        val meta = finished()
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals(emptyList<RecordGap>(), meta.gaps)
    }

    @Test fun losingTheOnlySourceKeepsTryingThenSaysWhy() = runBlocking {
        timing = LossTiming(retryMillis = listOf(20, 40), confirmMillis = 60, giveUpMillis = 300)
        val lost = MutableStateFlow(false)
        val tries = AtomicInteger()
        val mic = source(DataSourceId.MICROPHONE, flow {
            emit(SourceRow(System.nanoTime(), doubleArrayOf(-20.0)))
            lost.value = true
            awaitCancellation()
        }, lost = lost) { tries.incrementAndGet() }
        start(plan(mic))
        val meta = finished()
        assertEquals(RecordStatus.SOURCE_LOST, meta.status)
        assertEquals(1L, meta.rowCount)
        assertTrue("重开了 $tries 次", tries.get() >= 3)
        assertNull(meta.gaps.single().toMillis)
    }

    @Test fun aFileThatCannotBeCreatedIsReportedAndNothingIsLeft() = runBlocking {
        full = true
        val light = plan(source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true), duration = 50)
        assertEquals(BackgroundStart.FAILED, withTimeout(10_000) { recorder.start(light) })
        assertNull(recorder.state.value)
        assertTrue(live.state.value.isEmpty())
        // 腾出地方以后还能再录
        full = false
        start(light)
        assertEquals(RecordStatus.COMPLETE, finished().status)
    }

    @Test fun leavingThePageWhileItStartsKeepsTheRecording() = runBlocking {
        val page = launch(start = CoroutineStart.UNDISPATCHED) { recorder.start(plan(source(DataSourceId.LIGHT, MutableSharedFlow()))) }
        page.cancelAndJoin()
        assertNotNull(withTimeout(10_000) { recorder.state.first { it?.recordId != null } })
        recorder.stop()
        assertEquals(RecordStatus.COMPLETE, finished().status)
    }

    @Test fun onlyRecordedSourcesStayOpenInTheBackground() = runBlocking {
        val lightGate = gate.of(DataSourceId.LIGHT.key)
        val other = gate.of(DataSourceId.PRESSURE.key)
        start(plan(source(DataSourceId.LIGHT, MutableSharedFlow())))
        assertNotNull(recorder.state.value?.recordId)
        foreground.value = false
        withTimeout(5_000) { other.first { !it } }
        assertTrue(lightGate.value)
        recorder.stop()
        finished()
        withTimeout(5_000) { lightGate.first { !it } }
        Unit
    }

    @Test fun sourcesThatNeverOpenStopTheRecordingRightAway() = runBlocking {
        // 一条读数都没有过：不用等到放弃的时候
        timing = LossTiming(retryMillis = listOf(20, 40), confirmMillis = 60, giveUpMillis = 60_000)
        val mic = source(DataSourceId.MICROPHONE, MutableSharedFlow(), lost = flowOf(true)) {}
        val gyroscope = source(DataSourceId.GYROSCOPE, MutableSharedFlow(), lost = flowOf(true)) {}
        start(plan(mic, gyroscope))
        assertEquals(RecordStatus.SOURCE_LOST, finished().status)
        assertNull(recorder.state.value)
        // 停了还能再录
        start(plan(source(DataSourceId.LIGHT, MutableSharedFlow()), duration = 50))
        withTimeout(5_000) { recorder.state.first { it == null } }
        assertEquals(2, store.records.value.size)
    }

    /** 光线这样变一次就不再报的：不等下一次变化、也不等停止，过一会儿就写进文件，app 被系统杀掉也还在。 */
    @Test fun theLastChangeIsWrittenWithoutWaitingForTheNext() = runBlocking {
        start(plan(source(DataSourceId.LIGHT, flowOf(SourceRow(1, doubleArrayOf(5.0))), onChange = true)))
        withTimeout(10_000) { store.records.first { it.single().rowCount == 1L } }
        recorder.stop()
        assertEquals(1L, finished().rowCount)
    }

    /** 有一个数据源的时刻跑到将来去了：当作现在的，不把整个文件的时间都带过去。 */
    @Test fun aClockThatRunsAheadDoesNotMoveTheWholeFile() = runBlocking {
        val ahead = steady(1.0, everyMillis = 50).map { SourceRow(it.timestampNanos + 3_600_000_000_000, it.values) }
        start(plan(source(DataSourceId.GYROSCOPE, ahead), source(DataSourceId.PRESSURE, steady(1000.0, everyMillis = 20)), duration = 800))
        val rows = lines(finished()).map { it.split(',') }
        assertTrue("最后一行在 ${rows.last()[0]} 秒", rows.last()[0].toDouble() < 5)
        assertTrue(rows.any { it[1].isNotEmpty() } && rows.count { it[2].isNotEmpty() } > 3)
    }

    @Test fun aReadingThatCameJustBeforeTheLossIsStillWritten() {
        val window = LatestWindow(keeps = true)
        fun next() = DoubleArray(1) { Double.NaN }.also { window.take(it, 0) }.single()
        window.add(doubleArrayOf(5.0))
        assertEquals(5.0, next(), 0.0)
        // 变了、还没轮到写就断了：写这一次，以后空着
        window.add(doubleArrayOf(500.0))
        window.lost()
        assertEquals(500.0, next(), 0.0)
        assertTrue(next().isNaN())
        window.add(doubleArrayOf(7.0))
        assertEquals(listOf(7.0, 7.0), listOf(next(), next()))
        window.lost()
        assertTrue(next().isNaN())
    }

    @Test fun mixerPutsLateReadingsBackInTheirRowAndNeverGoesBack() {
        val rows = mutableListOf<Pair<Long, List<Double?>>>()
        val mixer = RowMixer(listOf(1, 2), listOf(LatestWindow(), LatestWindow())) { t, v -> rows += t / 1_000_000 to v.map { x -> x.takeUnless { it.isNaN() } } }
        fun add(source: Int, millis: Long, vararg values: Double) = mixer.add(source, millis * 1_000_000, values)
        add(0, 100, 1.0)
        add(0, 111, 4.0)
        // 晚到几毫秒：排回它那一行
        add(1, 104, 2.0, 3.0)
        assertTrue(rows.isEmpty())
        // 攒够了才写；没有新读数，时间到了也写
        mixer.settle(620_000_000)
        assertEquals(listOf(100L to listOf(1.0, 2.0, 3.0)), rows)
        mixer.settle(621_000_000)
        assertEquals(111L to listOf(4.0, null, null), rows.last())
        // 晚得太多，它那一行早就写了：也不丢，时间不倒着走
        add(0, 900, 5.0)
        add(1, 300, 6.0, 7.0)
        add(1, 316, 8.0, 9.0)
        add(0, 1_600, 10.0)
        add(1, 700, 11.0, 12.0)
        mixer.finish(1_700_000_000)
        mixer.finish(1_701_000_000)
        assertEquals(
            listOf(
                300L to listOf(null, 6.0, 7.0), 316L to listOf(null, 8.0, 9.0), 900L to listOf(5.0, null, null), 900L to listOf(null, 11.0, 12.0),
                1_600L to listOf(10.0, null, null),
            ),
            rows.drop(2),
        )
    }

    /** 两条几乎同时到的各占一行；一直太快的每秒正好 100 条，留的是后来的。 */
    @Test fun mixerGivesEveryReadingItsOwnRow() {
        val rows = mutableListOf<Pair<Double, Double>>()
        fun mixer() = RowMixer(listOf(1), listOf(LatestWindow())) { t, v -> rows += t / 1e6 to v[0] }
        mixer().run {
            listOf(0.0, 40.0, 40.2, 60.0).forEachIndexed { i, t -> add(0, (t * 1e6).toLong(), doubleArrayOf(i.toDouble())) }
            finish(0)
        }
        assertEquals(listOf(0.0 to 0.0, 40.0 to 1.0, 50.0 to 2.0, 60.0 to 3.0), rows)
        rows.clear()
        mixer().run {
            repeat(4_000) { add(0, it * 2_500_000L, doubleArrayOf(it.toDouble())) }
            finish(0)
        }
        assertEquals(1_000.0, rows.size.toDouble(), 2.0)
        assertEquals(3_999.0, rows.last().second, 0.0)
        assertTrue(rows.zipWithNext().all { (a, b) -> b.first - a.first == 10.0 && b.second > a.second })
    }

    /** 各个数据源快慢不同、到得有早有晚，还有一阵一阵成批到的：每秒不到 100 条的一条不少，行再多也是每秒最多 100 行。 */
    @Test fun mixerKeepsEveryReadingWithoutWritingTooManyRows() {
        val random = Random(3)
        val ms = 1_000_000L
        repeat(300) { round ->
            // 每条隔多久、多晚才送到、攒多久送一批（毫秒）。前后两条的间隔、晚多少都有几毫秒的出入
            val periods = List(random.nextInt(1, 5)) { listOf(2.5, 5.0, 9.6, 10.0, 16.7, 16.7, 20.0, 200.0).random(random) }
            val delays = periods.map { random.nextInt(40) }
            val batches = periods.map { listOf(0, 0, 100, 400).random(random) }
            class Arrival(val source: Int, val time: Long, val arrives: Double, val value: Double)
            val arrivals = periods.flatMapIndexed { source, period ->
                val phase = random.nextDouble(period)
                val times = generateSequence(phase) { it + period }.takeWhile { it < 5_000 }.map { it + random.nextDouble(period / 4) }.toList()
                times.mapIndexed { i, t ->
                    val sent = if (batches[source] == 0) t + random.nextInt(3) else (t / batches[source]).toInt() * batches[source] + batches[source].toDouble()
                    Arrival(source, (t * ms).toLong(), sent + delays[source], i.toDouble())
                }
            }.sortedBy { it.arrives }
            val rows = mutableListOf<Pair<Long, DoubleArray>>()
            val mixer = RowMixer(periods.map { 1 }, periods.map { LatestWindow() }) { t, v -> rows += t to v.copyOf() }
            var settled = 0.0
            for (it in arrivals) {
                mixer.add(it.source, it.time, doubleArrayOf(it.value))
                // 录制时隔一会儿也会来一次
                if (it.arrives > settled + 525) {
                    settled = it.arrives
                    mixer.settle((settled * ms).toLong())
                }
            }
            mixer.finish(5_600 * ms)
            val what = "第 $round 次 $periods 晚 $delays 攒 $batches"
            assertTrue(what, rows.zipWithNext().all { (a, b) -> b.first - a.first >= RowMixer.MIN_GAP_NANOS })
            periods.forEachIndexed { source, period ->
                val times = arrivals.filter { it.source == source }.associate { it.value to it.time }
                val kept = rows.filterNot { it.second[source].isNaN() }.map { it.second[source] to it.first }
                if (period >= 10) assertEquals(what, times.keys.toList(), kept.map { it.first }) else assertTrue(what, kept.size >= 485)
                // 行的时刻和读数自己的时刻差不到 10 毫秒（挪过的最多晚 10 毫秒）
                assertTrue(what, kept.all { (value, at) -> kotlin.math.abs(at - times.getValue(value)) <= RowMixer.MIN_GAP_NANOS })
            }
        }
    }

    /** 隔一段记一行：丢了定位、读数都空着的那一段也有行，没来过读数的才没有。 */
    @Test fun mixerWritesAnEmptyRowForReadingsWithoutValues() {
        val rows = mutableListOf<Pair<Long, Double>>()
        val mixer = RowMixer(listOf(1), listOf(LatestWindow())) { t, v -> rows += t to v[0] }
        mixer.tick(1)
        mixer.collect(0, doubleArrayOf(3.0))
        mixer.tick(2)
        mixer.collect(0, doubleArrayOf(Double.NaN))
        mixer.tick(3)
        assertEquals(listOf(2L to 3.0, 3L to Double.NaN), rows)
    }
}
