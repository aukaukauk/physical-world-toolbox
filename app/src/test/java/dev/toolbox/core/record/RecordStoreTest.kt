package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val time = Instant.parse("2026-12-03T20:45:00Z").toEpochMilli()
    private val column = RecordColumn("db", "声级", "dB")
    private fun RecordStore.begin(title: String = "声级计") = start(ToolId.SOUND_LEVEL, null, title, listOf(column))
    private fun sidecar(root: File, id: String) = File(root, "$id.properties")

    @Test fun impossibleColumnCountIsRejectedBeforeBuildingTheColumnList() = runBlocking {
        val root = temp.newFolder()
        val valid = RecordStore(root).begin().stop()
        val broken = sidecar(root, "incomplete")
        broken.writeText("id=incomplete\ncolumns=12000\ncolumn.0.key=a\ncolumn.0.label=A\n")
        val error = assertThrows(IllegalArgumentException::class.java) { loadMeta(broken) }
        assertTrue(error.message.orEmpty().contains("列数"))
        assertEquals(valid.id, RecordStore(root).records.value.single().id)
        assertTrue(broken.exists())
    }

    @Test fun csvUsesBomRfcQuotingAndLocaleIndependentPrecision() = runBlocking {
        // RFC 4180 第 2 节第 1、6、7 条：CRLF、带逗号/换行的引号字段、双写引号。
        val rfcFields = listOf(RecordColumn("a", "aaa", null), RecordColumn("b", "b\"bb", null), RecordColumn("c", "ccc", null))
        assertEquals("\uFEFF时间 (s),aaa,\"b\"\"bb\",ccc\r\n", csvHeader(rfcFields).toString(Charsets.UTF_8))
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            val store = RecordStore(temp.newFolder()) { time }
            val rec = store.start(null, "来源", "测试", listOf(
                RecordColumn("x", "左,\"右\"\r\n轴", "米"), RecordColumn("y", "无单位", null),
            ))
            val sample = doubleArrayOf(12345.678987, Double.NaN)
            rec.append(1_234_567_890L, sample)
            sample[0] = 999.0
            rec.append(500, doubleArrayOf(0.0000001234567899, -987654321.9))
            rec.append(2_000_000_000, doubleArrayOf(Double.POSITIVE_INFINITY, -0.0))
            val meta = rec.stop()
            val expected = "\uFEFF时间 (s),\"左,\"\"右\"\"\r\n轴 (米)\",无单位\r\n" +
                "1.234568,12345.679,\r\n0.000001,0.00000012345679,-987654322\r\n2.000000,,0\r\n"
            assertArrayEquals(expected.toByteArray(), store.csvFile(meta.id).readBytes())
            assertEquals(expected.toByteArray().size.toLong(), meta.fileBytes)
            assertEquals(3L, meta.rowCount)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun metadataRoundTripsUnicodeNullsAndOrdering() = runBlocking {
        val root = temp.newFolder()
        var now = time
        val store = RecordStore(root) { now }
        val first = store.begin()
        now++
        val columns = mutableListOf(RecordColumn("n", "原始值", null))
        val title = "源记录\n=原名\\中文"
        val second = store.start(null, "s-源=键", title, columns)
        columns.clear()
        val third = store.begin()
        val thirdMeta = third.stop()
        val secondMeta = second.stop()
        val firstMeta = first.stop()
        val expected = listOf(thirdMeta, secondMeta, firstMeta)
        assertEquals(expected, store.records.value)
        assertEquals(expected, RecordStore(root).records.value)
        assertEquals(listOf(RecordColumn("n", "原始值", null)), secondMeta.columns)
        assertEquals(time + 1, firstMeta.endedAtEpochMillis)
        assertEquals(RecordStopReason.USER, secondMeta.stopReason)
    }

    @Test fun independentWritersRenameDeleteAndRepeatedStops() = runBlocking {
        val store = RecordStore(temp.newFolder()) { time }
        val old = store.begin().stop()
        val a = store.begin("甲")
        val b = store.begin("乙")
        val producers = listOf(a, b).map { rec ->
            async(Dispatchers.Default) {
                repeat(200) { rec.append(it * 1000L, doubleArrayOf(it.toDouble())) }
            }
        }
        store.rename(a.meta.value.id, "改名")
        store.delete(old.id)
        store.recover()
        producers.awaitAll()
        val stopped = listOf(a, a, b).map { async(Dispatchers.Default) { it.stop() } }.awaitAll()
        assertEquals(stopped[0], stopped[1])
        assertEquals("改名", stopped[0].title)
        assertEquals(200L, stopped[0].rowCount)
        assertEquals(200L, stopped[2].rowCount)
        assertEquals(2, store.records.value.size)
        store.rename(stopped[2].id, "乙改名")
        assertEquals("乙改名", store.records.value.first { it.id == stopped[2].id }.title)
        assertFalse(store.records.value.any { it.id == old.id })
        a.append(0, doubleArrayOf(-1.0))
        assertEquals(200L, a.stop().rowCount)
    }

    @Test fun discardIsIdempotentAcrossThreadsAndOldHandlesCannotDeleteNewRows() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        rec.append(42, doubleArrayOf(42.0))
        val id = rec.meta.value.id
        val csv = store.csvFile(id)
        assertThrows(IllegalStateException::class.java) { store.delete(id) }
        coroutineScope {
            awaitAll(async(Dispatchers.IO) { rec.discard() }, async(Dispatchers.Default) { rec.discard() })
        }
        assertFalse(csv.exists())
        assertFalse(sidecar(root, id).exists())
        assertTrue(store.records.value.isEmpty())
        val replacement = store.begin()
        rec.discard()
        assertNotEquals(id, replacement.meta.value.id)
        assertEquals(replacement.stop(), store.records.value.single())
    }

    @Test fun recoveryCountsOnlyCompleteRowsAndPreservesMultilineHeader() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.start(null, "sensor-x", "被中断", listOf(RecordColumn("x", "含\r\n换行", null)))
        val id = rec.meta.value.id
        val initialMeta = sidecar(root, id).readBytes()
        rec.append(0, doubleArrayOf(1.0))
        rec.append(1_000_000, doubleArrayOf(2.0))
        rec.stop()
        val file = store.csvFile(id)
        val validLength = file.length()
        file.appendText("0.003000,3\r")
        sidecar(root, id).writeBytes(initialMeta)
        val restarted = RecordStore(root)
        val recovered = restarted.records.value.single()
        assertEquals(2L, recovered.rowCount)
        assertEquals(validLength, recovered.fileBytes)
        assertEquals(validLength, file.length())
        assertFalse(recovered.complete)
        assertEquals(null, recovered.endedAtEpochMillis)
        assertEquals(RecordStopReason.INTERRUPTED, recovered.stopReason)
        restarted.recover()
        assertEquals(recovered, RecordStore(root).records.value.single())
    }

    /** 收拾一条中断的录制要把整个文件读一遍（最大 2 GB）；收拾过、文件没再变的，下次启动不再读。 */
    @Test fun recoveredRecordingIsReadAgainOnlyWhenItsFileChanged() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        val id = rec.meta.value.id
        val initialMeta = sidecar(root, id).readBytes()
        rec.append(0, doubleArrayOf(1.0))
        rec.append(1_000_000, doubleArrayOf(2.0))
        rec.stop()
        sidecar(root, id).writeBytes(initialMeta)
        val recovered = RecordStore(root).records.value.single()
        assertEquals(2L, recovered.rowCount)
        // 长度不变、换行没了：真去读的话只数得出一行
        val file = store.csvFile(id)
        val bytes = file.readBytes()
        val changed = bytes.copyOf().also { it[it.size - 2] = '1'.code.toByte() }
        file.writeBytes(changed)
        assertEquals(recovered, RecordStore(root).records.value.single())
        assertArrayEquals(changed, file.readBytes())
        // 长度变了：重新收拾
        file.writeBytes(bytes + "0.002000,3".toByteArray())
        assertEquals(recovered, RecordStore(root).records.value.single())
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun recoveryRestoresTruncatedHeaderAndFinishesInterruptedDeletion() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        val id = rec.meta.value.id
        val initialMeta = sidecar(root, id).readBytes()
        val csv = store.csvFile(id)
        val header = csv.readBytes()
        rec.stop()
        csv.writeBytes(header.copyOf(2))
        sidecar(root, id).writeBytes(initialMeta)
        val recovered = RecordStore(root).records.value.single()
        assertArrayEquals(header, csv.readBytes())
        assertEquals(0L, recovered.rowCount)
        assertTrue(sidecar(root, id).renameTo(File(root, "$id.deleting")))
        assertTrue(RecordStore(root).records.value.isEmpty())
        assertFalse(csv.exists())
    }

    @Test fun preservesShortDamagedCsvAndLoadsOtherRecords() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val damaged = store.begin()
        val id = damaged.meta.value.id
        val file = store.csvFile(id)
        val initial = sidecar(root, id).readBytes()
        damaged.stop()
        val other = store.begin().stop()
        // 尾部貌似完整的数值行，内容却不匹配表头前缀。也覆盖只匹配 BOM 的情况。
        for (bad in listOf("12,34\r\n", "\uFEFF坏")) {
            file.writeText(bad)
            sidecar(root, id).writeBytes(initial)
            val restarted = RecordStore(root)
            restarted.recover()
            assertEquals(listOf(other), restarted.records.value)
            assertArrayEquals(bad.toByteArray(), file.readBytes())
            assertArrayEquals(initial, sidecar(root, id).readBytes())
        }
    }

    /** 存储满着的时候重开应用：没录完的那条旁文件写不进去，也照样列出来、删得掉，别的记录不受影响；能写了下次启动再写。 */
    @Test fun aSidecarThatCannotBeWrittenHidesNothing() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val other = store.begin("以前的").stop()
        val rec = store.begin("写满的")
        val id = rec.meta.value.id
        val initial = sidecar(root, id).readBytes()
        rec.append(0, doubleArrayOf(1.0))
        rec.append(1_000_000, doubleArrayOf(2.0))
        rec.stop()
        sidecar(root, id).writeBytes(initial)
        // 旁文件先写到临时文件再换过去：把那个名字占住，就怎么也写不成
        val blocker = File(root, "$id.properties.tmp")
        assertTrue(blocker.mkdir())
        File(blocker, "x").writeText("x")
        val full = RecordStore(root)
        assertEquals(setOf(other.id, id), full.records.value.map { it.id }.toSet())
        val recovered = full.records.value.single { it.id == id }
        assertEquals(2L, recovered.rowCount)
        assertEquals(RecordStopReason.INTERRUPTED, recovered.stopReason)
        assertArrayEquals(initial, sidecar(root, id).readBytes())
        // 能写了
        assertTrue(blocker.deleteRecursively())
        assertEquals(recovered, RecordStore(root).records.value.single { it.id == id })
        assertFalse(initial.contentEquals(sidecar(root, id).readBytes()))
        // 还满着就删掉它
        sidecar(root, id).writeBytes(initial)
        assertTrue(blocker.mkdir())
        File(blocker, "x").writeText("x")
        RecordStore(root).run {
            delete(id)
            assertEquals(listOf(other), records.value)
        }
        assertFalse(store.csvFile(id).exists())
    }

    /** 数据文件打不开的（这里是同名的文件夹）：没录完的照样列出来，不拦着别的记录。 */
    @Test fun aFileThatCannotBeReadHidesNothing() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val other = store.begin("以前的").stop()
        val rec = store.begin("坏的")
        val id = rec.meta.value.id
        val initial = sidecar(root, id).readBytes()
        rec.stop()
        val csv = store.csvFile(id)
        assertTrue(csv.delete() && csv.mkdir())
        sidecar(root, id).writeBytes(initial)
        val restarted = RecordStore(root)
        assertEquals(setOf(other.id, id), restarted.records.value.map { it.id }.toSet())
        assertEquals(RecordStopReason.INTERRUPTED, restarted.records.value.single { it.id == id }.stopReason)
    }

    /** 写入出错时从上次登记的地方往后看，前面的不重读；登记的对不上文件就从头数。 */
    @Test fun aFailedWriteOnlyLooksPastWhatWasAlreadyWritten() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        rec.append(0, doubleArrayOf(1.0))
        rec.append(1_000_000, doubleArrayOf(2.0))
        val done = rec.stop()
        val file = store.csvFile(done.id)
        file.appendText("0.002000,3\r\n0.003000,4")
        val whole = file.readBytes()
        val after = recoverCsv(file, done, written = true)
        assertEquals(3L, after.rowCount)
        assertEquals(done.fileBytes + "0.002000,3\r\n".length, after.fileBytes)
        assertEquals(after.fileBytes, file.length())
        // 前面的换行没了：不看前面的就不知道，还是三行；从头数只有两行
        val changed = whole.copyOf().also { it[done.fileBytes.toInt() - 2] = '1'.code.toByte() }
        file.writeBytes(changed)
        assertEquals(3L, recoverCsv(file, done, written = true).rowCount)
        file.writeBytes(changed)
        assertEquals(2L, recoverCsv(file, done).rowCount)
        // 文件比登记的短、登记的还不到表头：从头数
        file.writeBytes(whole)
        assertEquals(3L, recoverCsv(file, done.copy(fileBytes = whole.size + 9L, rowCount = 50), written = true).rowCount)
        file.writeBytes(whole)
        assertEquals(3L, recoverCsv(file, done.copy(fileBytes = 1, rowCount = 50), written = true).rowCount)
    }

    @Test fun immediateDeletionFromEitherCompletionFlowDoesNotResurrectRecord() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        for (observeSession in listOf(false, true)) {
            val rec = store.begin()
            val id = rec.meta.value.id
            val csv = store.csvFile(id)
            // 在发布终态的线程上同步恢复，直接从终态观察者删除同一条记录。
            val observer = async(Dispatchers.Unconfined) {
                if (observeSession) rec.meta.first { it.complete }
                else store.records.first { list -> list.any { it.id == id && it.complete } }
                store.delete(id)
                assertTrue(store.records.value.isEmpty())
            }
            assertEquals(id, rec.stop().id)
            observer.await()
            assertFalse(csv.exists())
            assertFalse(sidecar(root, id).exists())
            assertTrue(store.records.value.isEmpty())
            assertTrue(RecordStore(root).records.value.isEmpty())
        }
    }

    @Test fun gapObserversCanRenameWithoutAnOlderWriteReplacingTheSidecar() = runBlocking {
        for (session in listOf(true, false)) {
            val root = temp.newFolder()
            val store = RecordStore(root) { time }
            val rec = store.begin()
            val id = rec.meta.value.id
            val gaps = listOf(RecordGap(0, 42))
            val observer = async(Dispatchers.Unconfined) {
                if (session) rec.meta.first { it.gaps == gaps }
                else store.records.first { it.single().gaps == gaps }
                store.rename(id, "改过的标题")
            }
            try {
                rec.setGaps(gaps)
                withTimeout(5_000) { observer.await() }
                assertEquals("改过的标题", rec.meta.value.title)
                assertEquals(rec.meta.value, store.records.value.single())
                assertEquals(rec.meta.value, loadMeta(sidecar(root, id)))
            } finally {
                rec.stop()
            }
        }
    }

    @Test fun failedGapPersistenceKeepsItInMemoryAndRetriesAtFinish() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        val id = rec.meta.value.id
        val gaps = listOf(RecordGap(0, 42))
        val blocker = File(root, "$id.properties.tmp")
        try {
            assertTrue(blocker.mkdir())
            assertThrows(IOException::class.java) { rec.setGaps(gaps) }
            assertEquals(gaps, rec.meta.value.gaps)
            assertEquals(gaps, store.records.value.single().gaps)
            assertTrue(loadMeta(sidecar(root, id)).gaps.isEmpty())
        } finally {
            if (blocker.exists()) assertTrue(blocker.delete())
            rec.stop()
        }
        assertEquals(gaps, RecordStore(root).records.value.single().gaps)
    }

    @Test fun writeErrorObserversSeeTheFinalRowsAndCanRenameOrDeleteImmediately() = runBlocking {
        for (session in listOf(true, false)) for (remove in listOf(true, false)) {
            val root = temp.newFolder()
            var closing = false
            // 让 CSV 正常写完一行，只在收尾的取时刻处触发写入失败处理。
            val store = RecordStore(root) {
                if (closing) throw IOException("模拟收尾失败")
                time
            }
            val rec = store.begin()
            val id = rec.meta.value.id
            val observer = async(Dispatchers.Unconfined) {
                val end = if (session) rec.meta.first { it.stopReason == RecordStopReason.WRITE_ERROR }
                else store.records.first { it.single().stopReason == RecordStopReason.WRITE_ERROR }.single()
                assertEquals(1L, end.rowCount)
                if (remove) store.delete(id) else store.rename(id, "保留这一行")
            }
            rec.append(42, doubleArrayOf(1.0))
            closing = true
            assertTrue(runCatching { rec.stop() }.exceptionOrNull() is IOException)
            withTimeout(5_000) { observer.await() }
            val records = store.records.value
            if (remove) {
                assertTrue(records.isEmpty())
                assertFalse(sidecar(root, id).exists())
            } else {
                assertEquals("保留这一行", records.single().title)
                assertEquals(1L, records.single().rowCount)
            }
            assertEquals(records, RecordStore(root).records.value)
        }
    }

    @Test fun idleWriterFlushesWithoutAnotherAppendOrStop() = runBlocking {
        val store = RecordStore(temp.newFolder(), { time }, RecordingLimits(flushMillis = 40))
        val rec = store.begin()
        rec.append(0, doubleArrayOf(5.0))
        val live = withTimeout(5000) { rec.meta.first { it.rowCount == 1L } }
        assertFalse(live.complete)
        assertEquals(live.fileBytes, store.csvFile(live.id).length())
        assertEquals(live, store.records.value.single())
        rec.stop()
        Unit
    }

    @Test fun automaticallyClosesOnRowAndByteLimits() = runBlocking {
        suspend fun capped(limits: RecordingLimits, expected: RecordStopReason, expectedRows: Long) {
            val root = temp.newFolder()
            val store = RecordStore(root, { time }, limits)
            val rec = store.begin()
            repeat(4) { rec.append(0, doubleArrayOf(1.0)) }
            val final = withTimeout(5000) { rec.meta.first { it.complete } }
            assertEquals(expected, final.stopReason)
            assertEquals(expectedRows, final.rowCount)
            assertEquals(final.fileBytes, store.csvFile(final.id).length())
            assertTrue(final.fileBytes <= limits.bytes)
            assertEquals(final, rec.stop())
            assertEquals(final, RecordStore(root).records.value.single())
        }
        capped(RecordingLimits(rows = 2), RecordStopReason.ROW_LIMIT, 2)
        // 每条 “0.000000,1\r\n” 占 12 字节。多出 1 字节时也不会写下半行。
        val header = "\uFEFF时间 (s),声级 (dB)\r\n".toByteArray().size.toLong()
        capped(RecordingLimits(bytes = header + 12), RecordStopReason.SIZE_LIMIT, 1)
        capped(RecordingLimits(bytes = header + 13), RecordStopReason.SIZE_LIMIT, 1)
    }

    @Test fun overloadStopsExplicitlyAndDrainsEveryAcceptedSample() = runTest {
        val store = RecordStore(
            temp.newFolder(), { time }, RecordingLimits(queueRows = 2), StandardTestDispatcher(testScheduler),
        )
        val rec = store.begin()
        // 写协程尚未获得调度，前两行入队，第三行触发容量保护。
        repeat(4) { rec.append(it * 1000L, doubleArrayOf(it.toDouble())) }
        val closed = rec.stop()
        assertEquals(RecordStopReason.BUFFER_LIMIT, closed.stopReason)
        assertEquals(2L, closed.rowCount)
        assertTrue(store.csvFile(closed.id).readText().endsWith("0.000000,0\r\n0.000001,1\r\n"))
    }

    @Test fun recoversWhenCreationStopsAfterSidecarButBeforeCsv() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        val id = rec.meta.value.id
        val file = store.csvFile(id)
        val initialMeta = sidecar(root, id).readBytes()
        rec.stop()
        assertTrue(file.delete())
        sidecar(root, id).writeBytes(initialMeta)
        val recovered = RecordStore(root).records.value.single()
        assertEquals(RecordStopReason.INTERRUPTED, recovered.stopReason)
        assertEquals(0L, recovered.rowCount)
        assertEquals("\uFEFF时间 (s),声级 (dB)\r\n", file.readText())
    }

    @Test fun recordsOfARemovedToolStayListedWithoutTheTool() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val meta = store.start(ToolId.SOUND_LEVEL, "mic", "电网频率", listOf(column)).stop()
        // 元数据里记的工具已经不在目录里（例如删掉的电网频率表）
        val file = sidecar(root, meta.id)
        val text = file.readText(Charsets.UTF_8)
        assertTrue(text.contains("tool=SOUND_LEVEL"))
        file.writeText(text.replace("tool=SOUND_LEVEL", "tool=MAINS_FREQUENCY"), Charsets.UTF_8)
        val restored = RecordStore(root).records.value.single()
        assertEquals(meta.copy(tool = null), restored)
        assertEquals("mic", restored.sourceKey)
    }

    @Test fun validatesKeysShapeAndSanitizesSuggestedNames() = runBlocking {
        val store = RecordStore(temp.newFolder()) { time }
        assertThrows(IllegalArgumentException::class.java) { RecordColumn("N,1", "错", null) }
        assertThrows(IllegalArgumentException::class.java) { store.start(null, null, "", listOf(column, column)) }
        assertThrows(IllegalArgumentException::class.java) { store.csvFile("../越界") }
        val rec = store.begin(" ../声级:计*? ")
        assertThrows(IllegalArgumentException::class.java) { rec.append(-1, doubleArrayOf(1.0)) }
        assertThrows(IllegalArgumentException::class.java) { rec.append(0, doubleArrayOf()) }
        val id = rec.stop().id
        val suffix = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm", Locale.ROOT)
            .format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
        assertEquals("声级_计_${suffix}.csv", store.suggestedFileName(id))
        store.rename(id, "***")
        assertEquals("录制_${suffix}.csv", store.suggestedFileName(id))
        store.rename(id, "🔬".repeat(100))
        assertTrue(store.suggestedFileName(id).toByteArray().size <= 255)
    }
}
