package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecorderTest {
    @get:Rule val temp = TemporaryFolder()

    private val wall = Instant.parse("2026-12-03T12:45:00Z").toEpochMilli()
    private val nanos = AtomicLong(1_000_000_000L)
    private val columns = listOf(RecordColumn("laf", "A 计权声级 LAF", "dB(A)"), RecordColumn("user_offset", "校准偏移", "dB"))
    private val scopes = mutableListOf<CoroutineScope>()

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }

    @After fun tearDown() = scopes.forEach { it.cancel() }

    private fun recorder(
        store: () -> RecordStore,
        scope: CoroutineScope = newScope(),
    ) = Recorder(store, scope, newScope(), clock = nanos::get, wallClock = { wall }, tickMillis = 10)

    private suspend fun Recorder.await(predicate: (RecorderState) -> Boolean): RecorderState =
        withTimeout(5_000) { state.first(predicate) }

    private suspend fun Recorder.awaitRecording() = await { it is RecorderState.Recording } as RecorderState.Recording

    private suspend fun Recorder.awaitEnd() = await { it is RecorderState.Saved || it is RecorderState.Failed }

    @Test fun theObservationFileRejectsOldEpochsAlongWithItsCsvSummary() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val rec = recorder({ store })
        val attachment = RecordAttachment("rinex_obs", "obs", "观测文件", "application/octet-stream")
        rec.start(null, "原始观测量", columns, "gnss-raw", attachment = attachment)
        val id = rec.awaitRecording().recordId
        for (step in -1..1) {
            rec.appendWithAttachment(doubleArrayOf(step.toDouble(), 0.0), nanos.get() + step) {
                it.append("epoch $step\n".toByteArray())
            }
        }
        rec.stop()
        rec.appendWithAttachment(doubleArrayOf(2.0, 0.0), nanos.get() + 2L) { error("已经停止") }
        assertTrue(rec.awaitEnd() is RecorderState.Saved)
        assertEquals(2, store.csvFile(id).readLines().drop(1).size)
        assertEquals("epoch 0\nepoch 1\n", requireNotNull(store.attachmentFile(id)).readText())
    }

    @Test fun startAppendStopWritesRowsWithElapsedSecondsAndSaves() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val rec = recorder({ store })
        assertEquals(RecorderState.Idle, rec.state.value)
        rec.append(doubleArrayOf(1.0, 0.0)) // 没在录：忽略
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        val recording = rec.awaitRecording()
        assertTrue(rec.isRecording)
        assertTrue(rec.state.value.isActive)
        // 开始之前的读数（重放的旧帧）丢掉
        rec.append(doubleArrayOf(9.0, 9.0), timestampNanos = nanos.get() - 1)
        nanos.addAndGet(20_000_000)
        rec.append(doubleArrayOf(46.25, -2.5))
        nanos.addAndGet(20_000_000)
        rec.append(doubleArrayOf(Double.NaN, -2.5))
        // 时长在走
        nanos.addAndGet(1_000_000_000)
        val ticking = rec.await { it is RecorderState.Recording && it.elapsedNanos >= 1_040_000_000 } as RecorderState.Recording
        assertEquals(2L, ticking.rows)
        rec.stop()
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(recording.recordId, saved.recordId)
        assertEquals(2L, saved.rows)
        assertEquals(RecordStopReason.USER, saved.reason)
        assertEquals(StopCause.USER, saved.cause)
        assertFalse(rec.isRecording)
        val meta = store.records.value.single()
        assertTrue(meta.complete)
        assertEquals(RecordStatus.COMPLETE, meta.status)
        assertEquals("声级计 12月3日 ${localClock(wall)}", meta.title)
        val text = store.csvFile(meta.id).readText()
        assertTrue(text, text.endsWith("0.020000,46.25,-2.5\r\n0.040000,,-2.5\r\n"))
        // 提示看过了回到空闲；再开始一次是新的一条
        rec.dismiss()
        assertEquals(RecorderState.Idle, rec.state.value)
    }

    @Test fun initialValueFillsOnlyTheNamedEmptyRecording() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val rec = recorder({ store })
        val seed = doubleArrayOf(51.0, 0.0)
        val real = doubleArrayOf(47.5, -2.0)
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        val first = rec.awaitRecording().recordId
        rec.append(real, nanos.get() - 1L)
        rec.seedIfEmpty(first, seed)
        rec.seedIfEmpty(first, seed)
        nanos.addAndGet(100_000_000L)
        rec.append(real)
        rec.stop()
        assertEquals(2L, (rec.awaitEnd() as RecorderState.Saved).rows)
        assertEquals(listOf("0.000000,51,0", "0.100000,47.5,-2"), store.csvFile(first).readLines().drop(1))
        rec.dismiss()

        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        val second = rec.awaitRecording().recordId
        rec.seedIfEmpty(first, seed)
        rec.append(real)
        rec.seedIfEmpty(second, seed)
        rec.stop()
        assertEquals(1L, (rec.awaitEnd() as RecorderState.Saved).rows)
        assertEquals(listOf("0.000000,47.5,-2"), store.csvFile(second).readLines().drop(1))
    }

    @Test fun competingInitialAndRealValuesNeverLoseAnActualRow() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val rec = recorder({ store })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        val id = rec.awaitRecording().recordId
        val wait = CountDownLatch(1)
        val threads = List(8) { i ->
            kotlin.concurrent.thread {
                wait.await()
                if (i < 4) rec.seedIfEmpty(id, doubleArrayOf(-1.0, 0.0))
                else rec.append(doubleArrayOf(i.toDouble(), 1.0))
            }
        }
        wait.countDown()
        threads.forEach { it.join() }
        rec.stop()
        rec.awaitEnd()
        val rows = store.csvFile(id).readLines().drop(1).map { it.split(',')[1].toDouble().toInt() }
        assertEquals(listOf(4, 5, 6, 7), rows.filter { it > 0 }.sorted())
        assertTrue(rows.size in 4..5)
        if (rows.size == 5) assertEquals(-1, rows.first())
    }

    /** 切走、锁屏后没人看时长：不再更新，行照收照写；回到前台马上接着走，停在后台时停止也照常收尾。 */
    @Test fun elapsedTimePausesOutOfSightWhileRowsKeepComing() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val visible = MutableStateFlow(true)
        val rec = Recorder(
            { store }, newScope(), newScope(), clock = nanos::get, wallClock = { wall }, tickMillis = 10,
            whenVisible = { visible.first { it } },
        )
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.awaitRecording()
        visible.value = false
        delay(60)
        val hidden = rec.state.value
        nanos.addAndGet(1_000_000_000)
        rec.append(doubleArrayOf(46.25, 0.0))
        delay(60)
        assertEquals(hidden, rec.state.value)
        visible.value = true
        val shown = rec.await { it is RecorderState.Recording && it.elapsedNanos >= 1_000_000_000 } as RecorderState.Recording
        assertEquals(1L, shown.rows)
        visible.value = false
        delay(60)
        rec.append(doubleArrayOf(47.0, 0.0))
        rec.stop()
        assertEquals(2L, (rec.awaitEnd() as RecorderState.Saved).rows)
    }

    @Test fun repeatedStartAndStopAreHarmless() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val rec = recorder({ store })
        rec.stop()
        rec.dismiss()
        assertEquals(RecorderState.Idle, rec.state.value)
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.awaitRecording()
        rec.stop()
        rec.stop()
        rec.awaitEnd()
        assertEquals(1, store.records.value.size)
        // 在录时 dismiss 不起作用
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns, title = "第二条")
        rec.awaitRecording()
        rec.dismiss()
        assertTrue(rec.state.value is RecorderState.Recording)
        rec.stop()
        assertEquals("第二条", (rec.awaitEnd() as RecorderState.Saved).let { s -> store.records.value.first { it.id == s.recordId }.title })
    }

    @Test fun leavingTheScreenStopsAndSavesEvenAfterTheViewModelScopeIsGone() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val vmScope = newScope()
        val rec = recorder({ store }, vmScope)
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.awaitRecording()
        nanos.addAndGet(1_000_000)
        rec.append(doubleArrayOf(50.0, 0.0))
        // ViewModel 清掉：viewModelScope 先取消，再 onCleared → close()
        vmScope.cancel()
        rec.close()
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(StopCause.LEFT_SCREEN, saved.cause)
        assertEquals(1L, saved.rows)
        val meta = store.records.value.single()
        assertTrue(meta.complete)
        assertEquals(RecordStopReason.USER, meta.stopReason)
    }

    @Test fun stopWhileTheFileIsStillBeingCreatedStillSaves() = runBlocking {
        val root = temp.newFolder()
        val gate = CountDownLatch(1)
        val store = RecordStore(root) { wall }
        val rec = recorder({ gate.await(); store })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        assertEquals(RecorderState.Starting, rec.state.value)
        assertTrue(rec.state.value.isActive)
        rec.stop(StopCause.LEFT_SCREEN)
        gate.countDown()
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(StopCause.LEFT_SCREEN, saved.cause)
        assertEquals(0L, saved.rows)
        assertTrue(store.records.value.single().complete)
    }

    @Test fun losingASourceWhileStartingKeepsTheFirstStopReason() = runBlocking {
        val store = RecordStore(temp.newFolder()) { wall }
        val gate = CountDownLatch(1)
        val rec = recorder({
            gate.await()
            store
        })
        rec.start(null, "原始观测量", columns, "gnss-raw")
        try {
            assertEquals(RecorderState.Starting, rec.state.value)
            assertFalse(rec.isRecording)
            rec.stop(StopCause.SOURCE_LOST)
            rec.close()
        } finally {
            gate.countDown()
        }
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(StopCause.SOURCE_LOST, saved.cause)
        assertEquals(RecordStopReason.SOURCE_LOST, saved.reason)
        assertEquals(saved.reason, store.records.value.single().stopReason)
    }

    @Test fun pageGoneBeforeTheFileExistsClosesTheRecording() = runBlocking {
        val gate = CountDownLatch(1)
        val store = RecordStore(temp.newFolder()) { wall }
        val vmScope = newScope()
        val rec = recorder({ gate.await(); store }, vmScope)
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        vmScope.cancel()
        gate.countDown()
        rec.awaitEnd()
        // 没人调用 close() 也不会留下一条一直「正在录制」的记录
        assertTrue(store.records.value.single().complete)
    }

    @Test fun storeLimitEndsTheRecordingWithAnExplicitReason() = runBlocking {
        val store = RecordStore(temp.newFolder(), { wall }, RecordingLimits(rows = 3))
        val rec = recorder({ store })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.awaitRecording()
        repeat(5) {
            nanos.addAndGet(1_000_000)
            rec.append(doubleArrayOf(it.toDouble(), 0.0))
        }
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(StopCause.LIMIT, saved.cause)
        assertEquals(RecordStopReason.ROW_LIMIT, saved.reason)
        assertEquals(3L, saved.rows)
        assertFalse(rec.isRecording)
        assertEquals(RecordStatus.LIMITED, store.records.value.single().status)
    }

    @Test fun sizeLimitIsReportedAsSizeLimit() = runBlocking {
        val header = csvHeader(columns).size.toLong()
        val store = RecordStore(temp.newFolder(), { wall }, RecordingLimits(bytes = header + 15))
        val rec = recorder({ store })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.awaitRecording()
        repeat(4) { rec.append(doubleArrayOf(1.0, 0.0)) }
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(RecordStopReason.SIZE_LIMIT, saved.reason)
        assertEquals(StopCause.LIMIT, saved.cause)
    }

    @Test fun startFailureLeavesNothingBehind() = runBlocking {
        val rec = recorder({ throw IOException("满了") })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        val failed = rec.awaitEnd() as RecorderState.Failed
        assertEquals(RecorderError.START_FAILED, failed.error)
        assertNull(failed.recordId)
        assertFalse(rec.isRecording)
        rec.dismiss()
        assertEquals(RecorderState.Idle, rec.state.value)
    }

    @Test fun writeErrorIsReportedAndKeepsTheRecord() = runBlocking {
        val root = temp.newFolder()
        // 写盘协程等我们放行：先把 CSV 换成一个目录，让它打开文件时出错
        val writer = TestCoroutineScheduler()
        val store = RecordStore(root, { wall }, RecordingLimits(), StandardTestDispatcher(writer))
        val rec = recorder({ store })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        val recording = rec.awaitRecording()
        val csv = store.csvFile(recording.recordId)
        assertTrue(csv.delete())
        assertTrue(File(csv.path).mkdir())
        writer.advanceUntilIdle()
        val failed = rec.awaitEnd() as RecorderState.Failed
        assertEquals(RecorderError.WRITE_FAILED, failed.error)
        assertEquals(recording.recordId, failed.recordId)
        assertEquals(RecordStatus.WRITE_FAILED, store.records.value.single().status)
    }

    /** 数据源断了停下来的：原因写进记录，不当成到了上限；重新打开应用也看得到。 */
    @Test fun losingTheSourceIsWrittenIntoTheRecord() = runBlocking {
        val root = temp.newFolder()
        val rec = recorder({ RecordStore(root) { wall } })
        rec.start(ToolId.SOUND_LEVEL, "声级计", columns)
        rec.awaitRecording()
        rec.append(doubleArrayOf(50.0, 0.0))
        rec.stop(StopCause.SOURCE_LOST)
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(StopCause.SOURCE_LOST, saved.cause)
        assertEquals(RecordStopReason.SOURCE_LOST, saved.reason)
        val meta = RecordStore(root).records.value.single()
        assertEquals(RecordStatus.SOURCE_LOST, meta.status)
        assertEquals(1L, meta.rowCount)
    }

    @Test fun gapsAreCountedFromTheStartOfTheRecording() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { wall }
        val rec = recorder({ store })
        rec.markGap(0, lost = true) // 没在录：忽略
        rec.start(null, "气压计、光线", columns)
        rec.awaitRecording()
        val began = nanos.get()
        rec.markGap(1, lost = false) // 没断过，好了也不记
        rec.markGap(1, lost = true, began + 1_200_000_000)
        rec.markGap(1, lost = true, began + 2_000_000_000) // 已经断着
        rec.markGap(0, lost = true, began - 5)
        rec.markGap(1, lost = false, began + 5_300_000_000)
        val gaps = listOf(RecordGap(1, 1_200, 5_300), RecordGap(0, 0))
        assertEquals(gaps, store.records.value.single().gaps)
        // 正在录的时候就已经写进旁文件
        assertTrue(File(root, "${store.records.value.single().id}.properties").readText().contains("gaps=1\\:1200-5300,0\\:0-"))
        rec.stop()
        rec.awaitEnd()
        assertEquals(gaps, RecordStore(root).records.value.single().gaps)
    }

    @Test fun gapsAreWrittenShortAndBadOnesAreSkipped() {
        val gaps = listOf(RecordGap(0, 1_200, 5_300), RecordGap(12, 90))
        assertEquals("0:1200-5300,12:90-", RecordGaps.encode(gaps))
        assertEquals(gaps, RecordGaps.decode(RecordGaps.encode(gaps)))
        assertEquals(emptyList<RecordGap>(), RecordGaps.decode(null))
        assertEquals(emptyList<RecordGap>(), RecordGaps.decode(""))
        assertEquals(listOf(RecordGap(1, 5)), RecordGaps.decode("x,1:5-,-1:2-3,0:9,0:1-99999999999999999999"))
        // 断断续续一整夜：记满为止，最后那一段照样能收尾
        val many = (1..500).fold(emptyList<RecordGap>()) { all, i -> RecordGaps.back(RecordGaps.lost(all, 0, i * 10L), 0, i * 10L + 5) }
        assertEquals(RecordGaps.MAX, many.size)
        assertTrue(many.all { it.toMillis == it.fromMillis + 5 })
        assertEquals(many, RecordGaps.decode(RecordGaps.encode(many)))
    }

    @Test fun formatsDurationsSizesRowsAndTimers() {
        assertEquals("0:00", RecordFormat.duration(-5))
        assertEquals("0:05", RecordFormat.duration(5_999))
        assertEquals("2:13", RecordFormat.duration(133_000))
        assertEquals("1:02:03", RecordFormat.duration(3_723_000))
        assertEquals("00:12", RecordFormat.timer(12_400_000_000))
        assertEquals("12:34", RecordFormat.timer(754_000_000_000))
        assertEquals("1:00:00", RecordFormat.timer(3_600_000_000_000))
        assertEquals("0 B", RecordFormat.bytes(0))
        assertEquals("999 B", RecordFormat.bytes(999))
        assertEquals("1.0 KB", RecordFormat.bytes(1_000))
        assertEquals("56.3 KB", RecordFormat.bytes(56_300))
        assertEquals("125 KB", RecordFormat.bytes(125_000))
        assertEquals("1.0 MB", RecordFormat.bytes(999_960))
        assertEquals("200 MB", RecordFormat.bytes(200_000_000))
        assertEquals("3.4 GB", RecordFormat.bytes(3_400_000_000))
        assertEquals("6,650", RecordFormat.rows(6_650))
        assertEquals("20,000,000", RecordFormat.rows(20_000_000))
    }

    @Test fun startTimeKindsAndDefaultTitle() {
        val zone = ZoneOffset.ofHours(8)
        val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli() // 当地 20:00
        fun at(iso: String) = RecordTime.of(Instant.parse(iso).toEpochMilli(), now, zone)
        assertEquals(RecordTime(RecordTime.Kind.TODAY, 2026, 12, 3, "14:20"), at("2026-12-03T06:20:00Z"))
        // 当地前一天 23:59
        assertEquals(RecordTime.Kind.YESTERDAY, at("2026-12-02T15:59:00Z").kind)
        assertEquals(RecordTime(RecordTime.Kind.THIS_YEAR, 2026, 11, 30, "09:05"), at("2026-11-30T01:05:00Z"))
        assertEquals(RecordTime.Kind.EARLIER, at("2025-12-31T01:00:00Z").kind)
        assertEquals("声级计 12月3日 20:45", RecordTitles.default("声级计", Instant.parse("2026-12-03T12:45:00Z").toEpochMilli(), zone))
        assertEquals("照度计 1月9日 08:05", RecordTitles.default("照度计", Instant.parse("2027-01-09T00:05:00Z").toEpochMilli(), zone))
    }

    @Test fun statusDistinguishesLiveInterruptedAndFinishedRecords() {
        val base = RecordMeta("a", ToolId.SOUND_LEVEL, null, "t", 1_000, null, columns, 0, 10, false)
        assertEquals(RecordStatus.RECORDING, base.status)
        assertNull(base.durationMillis)
        assertEquals(RecordStatus.INTERRUPTED, base.copy(stopReason = RecordStopReason.INTERRUPTED).status)
        assertEquals(RecordStatus.WRITE_FAILED, base.copy(stopReason = RecordStopReason.WRITE_ERROR).status)
        val done = base.copy(complete = true, endedAtEpochMillis = 4_000, stopReason = RecordStopReason.USER)
        assertEquals(RecordStatus.COMPLETE, done.status)
        assertEquals(3_000L, done.durationMillis)
        for (r in listOf(RecordStopReason.ROW_LIMIT, RecordStopReason.SIZE_LIMIT, RecordStopReason.BUFFER_LIMIT)) {
            assertEquals(RecordStatus.LIMITED, done.copy(stopReason = r).status)
        }
        assertEquals(RecordStatus.SOURCE_LOST, done.copy(stopReason = RecordStopReason.SOURCE_LOST).status)
    }

    private val attachment = RecordAttachment("rinex_obs", "obs", "RINEX", "application/octet-stream")

    @Test fun attachmentBlocksRunOnTheWriterAndReportSize() = runBlocking {
        val store = RecordStore(temp.newFolder(), { wall }, RecordingLimits(flushMillis = 10))
        val rec = recorder({ store })
        // 没在录：忽略，代码块不执行
        var ran = false
        rec.appendAttachment { ran = true }
        rec.start(null, "GNSS", columns, sourceKey = "gnss-raw", attachment = attachment)
        rec.awaitRecording()
        val caller = Thread.currentThread()
        val threads = mutableListOf<Thread>()
        repeat(3) { i ->
            nanos.addAndGet(1_000_000)
            rec.append(doubleArrayOf(i.toDouble(), 0.0))
            rec.appendAttachment { sink ->
                threads += Thread.currentThread()
                sink.append("> epoch $i\n".toByteArray())
            }
        }
        val live = rec.await { it is RecorderState.Recording && it.attachmentBytes == 30L } as RecorderState.Recording
        assertEquals(30L, live.attachmentBytes)
        rec.stop()
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertFalse(ran)
        assertEquals(3, threads.size)
        assertTrue(threads.none { it === caller })
        assertEquals(30L, saved.attachmentBytes)
        assertEquals(3L, saved.rows)
        assertEquals("> epoch 0\n> epoch 1\n> epoch 2\n", store.attachmentFile(saved.recordId)!!.readText())
        // 停了以后再写：忽略
        rec.appendAttachment { ran = true }
        assertFalse(ran)
    }

    @Test fun attachmentLimitStopsWithReasonAndWriteErrorFails() = runBlocking {
        val store = RecordStore(temp.newFolder(), { wall }, RecordingLimits(attachmentBytes = 10))
        val rec = recorder({ store })
        rec.start(null, "GNSS", columns, attachment = attachment)
        rec.awaitRecording()
        rec.appendAttachment { it.append("0123456".toByteArray()) }
        rec.appendAttachment { it.append("789ab".toByteArray()) }
        val saved = rec.awaitEnd() as RecorderState.Saved
        assertEquals(RecordStopReason.ATTACHMENT_LIMIT, saved.reason)
        assertEquals(StopCause.LIMIT, saved.cause)
        assertEquals(7L, saved.attachmentBytes)
        assertEquals(RecordStatus.LIMITED, store.records.value.single().status)

        // 代码块抛出别的异常：按写盘出错报告，已经写完的单元留着
        rec.dismiss()
        rec.start(null, "GNSS", columns, attachment = attachment)
        rec.awaitRecording()
        rec.appendAttachment { it.append("ok".toByteArray()) }
        rec.appendAttachment { it.append("half".toByteArray()); throw IOException("坏了") }
        val failed = rec.awaitEnd() as RecorderState.Failed
        assertEquals(RecorderError.WRITE_FAILED, failed.error)
        val meta = store.get(requireNotNull(failed.recordId))
        assertEquals(RecordStopReason.WRITE_ERROR, meta.stopReason)
        assertEquals(RecordStatus.WRITE_FAILED, meta.status)
        assertEquals("ok", store.attachmentFile(meta.id)!!.readText())
    }

    private fun localClock(epochMillis: Long): String {
        val t = Instant.ofEpochMilli(epochMillis).atZone(java.time.ZoneId.systemDefault())
        return String.format(java.util.Locale.ROOT, "%02d:%02d", t.hour, t.minute)
    }
}
