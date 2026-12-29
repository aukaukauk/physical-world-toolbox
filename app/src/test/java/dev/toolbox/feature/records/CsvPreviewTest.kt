package dev.toolbox.feature.records

import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingLimits
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class CsvPreviewTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun parsesRowsWithEmptyMissingAndExtraCells() {
        val out = DoubleArray(3)
        assertEquals(1.5, CsvPreviewReader.parseRow("1.500000,2,-3.25,7", out)!!, 0.0)
        assertArrayEquals(doubleArrayOf(2.0, -3.25, 7.0), out, 0.0)
        assertEquals(0.02, CsvPreviewReader.parseRow("0.020000,,4", out)!!, 0.0)
        assertTrue(out[0].isNaN())
        assertEquals(4.0, out[1], 0.0)
        assertTrue(out[2].isNaN())
        // 多出来的格子忽略，第一列不是数时整行不要
        assertEquals(3.0, CsvPreviewReader.parseRow("3,1,2,3,4,5", out)!!, 0.0)
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0), out, 0.0)
        assertNull(CsvPreviewReader.parseRow("", out))
        assertNull(CsvPreviewReader.parseRow("时间 (s),a", out))
        assertEquals(5.0, CsvPreviewReader.parseRow("5,x,1", out)!!, 0.0)
        assertTrue(out[0].isNaN())
    }

    @Test fun plainDecimalsAreTheSameNumbersTheStandardLibraryGives() {
        fun plain(text: String) = CsvPreviewReader.plainDecimal(text, 0, text.length)
        val random = Random(7)
        val written = listOf("0", "-0", "0.0", "-0.000", "7", "-7", "007", "5.", ".5", "-.25", "0.1", "0.3", "2.675", "1013.25", "123456789", "-0.000000001") +
            List(20_000) {
                // 和录制写下来的一样：最多九位有效数字，小数点在哪都有
                val digits = random.nextLong(1_000_000_000).toString()
                val point = random.nextInt(digits.length + 1)
                val zeros = "0".repeat(random.nextInt(6))
                (if (random.nextBoolean()) "-" else "") + digits.take(point).ifEmpty { "0" } + "." + zeros + digits.drop(point)
            } +
            List(2_000) { random.nextLong(1_000_000_000_000_000).toString().let { digits -> digits.dropLast(6).ifEmpty { "0" } + "." + digits.takeLast(6) } }
        for (text in written) {
            // 连正负零也要一样
            assertEquals(text, text.toDouble().toRawBits(), plain(text).toRawBits())
        }
        // 别的写法、太长的交给标准库
        for (text in listOf("", "-", ".", "-.", "+1", "1e5", "1.2.3", "--1", "1-", " 1", "１", "NaN", "Infinity", "1234567890123456", "0.00000000000000000000001")) {
            assertTrue(text, plain(text).isNaN())
        }
        // 只看给定的那一段
        assertEquals(-3.25, CsvPreviewReader.plainDecimal("1.5,-3.25,7", 4, 9), 0.0)
        // 整行：标准库认的写法照样认
        val out = DoubleArray(3)
        assertEquals(1e-3, CsvPreviewReader.parseRow("1e-3,+2.5,1234567890.12345678,-", out)!!, 0.0)
        assertArrayEquals(doubleArrayOf(2.5, 1234567890.12345678, Double.NaN), out, 0.0)
    }

    @Test fun downsamplerKeepsMinMaxPerBucketAndGrowsBucketsByMerging() {
        val s = PreviewDownsampler(bucketCount = 4, columns = 1, initialBucketSeconds = 1.0)
        // 0–4 秒：每段一行
        s.add(0.5, doubleArrayOf(1.0))
        s.add(1.5, doubleArrayOf(5.0))
        s.add(2.5, doubleArrayOf(-2.0))
        s.add(3.5, doubleArrayOf(3.0))
        var p = s.result()
        assertEquals(1.0, p.bucketSeconds, 0.0)
        assertEquals(4, p.usedBuckets)
        // 第 6 秒超出 4 段：段宽翻倍，(0,1)、(2,3) 合并
        s.add(6.0, doubleArrayOf(10.0))
        p = s.result()
        assertEquals(2.0, p.bucketSeconds, 0.0)
        assertEquals(4, p.usedBuckets)
        assertEquals(1.0, p.min(0, 0), 0.0)
        assertEquals(5.0, p.max(0, 0), 0.0)
        assertEquals(-2.0, p.min(0, 1), 0.0)
        assertEquals(3.0, p.max(0, 1), 0.0)
        assertFalse(p.hasRows(2))
        assertEquals(10.0, p.max(0, 3), 0.0)
        assertEquals(5L, p.rows)
        assertEquals(6.0, p.lastTimeSeconds!!, 0.0)
        assertEquals(-2.0 to 10.0, p.range(0))
        // 一下跳很远：连续翻倍直到放得下
        s.add(100.0, doubleArrayOf(0.0))
        p = s.result()
        assertEquals(32.0, p.bucketSeconds, 0.0)
        assertEquals(-2.0 to 10.0, p.range(0))
        assertEquals(4, p.usedBuckets)
    }

    @Test fun pointsGiveMinThenMaxAndBreakOnMissingReadings() {
        val s = PreviewDownsampler(bucketCount = 4, columns = 2, initialBucketSeconds = 1.0)
        s.add(0.2, doubleArrayOf(1.0, Double.NaN))
        s.add(0.7, doubleArrayOf(4.0, Double.NaN))
        s.add(1.5, doubleArrayOf(2.0, 7.0))
        s.add(3.5, doubleArrayOf(2.0, Double.POSITIVE_INFINITY))
        val p = s.result()
        val whole = TimeWindow(0, 3500)
        // 第 2 段（2–3 秒）没有行：跳过；同一段的最低最高在同一时刻；最低等于最高时只给一个点
        assertEquals(listOf(500L to 1f, 500L to 4f, 1500L to 2f, 3500L to 2f), points(p, 0, whole))
        val second = points(p, 1, whole)
        assertTrue(second[0].second.isNaN())
        assertEquals(1500L to 7f, second[1])
        assertTrue(second[2].second.isNaN())
        assertEquals(7.0 to 7.0, p.range(1))
    }

    @Test fun emptyAndOddBucketsAreHandled() {
        val p = PreviewDownsampler(400, 1).result()
        assertNull(p.lastTimeSeconds)
        assertNull(p.range(0))
        assertEquals(0, p.usedBuckets)
        assertThrows(IllegalArgumentException::class.java) { PreviewDownsampler(3, 1) }
        // 时间不对的行只计数
        val s = PreviewDownsampler(4, 1)
        s.add(Double.NaN, doubleArrayOf(1.0))
        s.add(-1.0, doubleArrayOf(1.0))
        assertEquals(2L, s.result().rows)
        assertEquals(0, s.result().usedBuckets)
    }

    @Test fun readsTheStoresCsvSkippingAHeaderWithQuotedLineBreaks() = runBlocking {
        // 一口气追加 5000 行：队列放大，免得写盘线程还没取走就满了（那是 BUFFER_LIMIT，另有测试）
        val store = RecordStore(temp.newFolder(), System::currentTimeMillis, RecordingLimits(queueRows = 8192))
        val columns = listOf(RecordColumn("a", "左,\"右\"\r\n轴", "m"), RecordColumn("b", "第二列", null))
        val rec = store.start(ToolId.SOUND_LEVEL, null, "测试", columns)
        for (i in 0 until 5_000) {
            rec.append(i * 10_000_000L, doubleArrayOf(i.toDouble(), if (i % 2 == 0) Double.NaN else -i.toDouble()))
        }
        val meta = rec.stop()
        var checkpoints = 0
        val p = CsvPreviewReader.read(store.csvFile(meta.id), meta.columns, buckets = 100) { checkpoints++ }
        assertEquals(5_000L, p.rows)
        assertEquals(49.99, p.lastTimeSeconds!!, 1e-9)
        assertEquals(0.0 to 4999.0, p.range(0))
        assertEquals(-4999.0 to -1.0, p.range(1))
        assertTrue(p.usedBuckets <= 100)
        assertTrue(checkpoints == 0) // 不到 8192 行不打断
        // 缓冲：每段两点以内
        val buffer = points(p, 0, TimeWindow(0, RecordChart.totalMillis(p)))
        assertTrue(buffer.isNotEmpty())
        assertTrue(buffer.zipWithNext().all { (a, b) -> a.first <= b.first })
    }

    @Test fun shortOrHeaderOnlyFilesGiveAnEmptyPreview() {
        val columns = listOf(RecordColumn("a", "A", null))
        val file = temp.newFile("x.csv")
        file.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte()))
        val p = CsvPreviewReader.read(file, columns)
        assertEquals(0L, p.rows)
        assertNull(p.lastTimeSeconds)
    }

    private fun points(p: RecordPreview, column: Int, window: TimeWindow): List<Pair<Long, Float>> {
        val buffer = RecordChart.buffer(p, ChartChoice(ChoiceLabel.Text(""), listOf(column)), window)
        val out = List(buffer.size) { buffer.timeAt(it) to buffer.valueAt(0, it) }
        return out
    }
}
