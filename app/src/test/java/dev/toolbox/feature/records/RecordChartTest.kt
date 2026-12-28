package dev.toolbox.feature.records

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordTitles
import dev.toolbox.ui.components.TimeSeriesBuffer
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordChartTest {

    private val xyz = listOf(RecordColumn("x", "加速度计 X 轴", "m/s²"), RecordColumn("y", "加速度计 Y 轴", "m/s²"), RecordColumn("z", "加速度计 Z 轴", "m/s²"))
    private val accuracy = RecordColumn("accuracy", "加速度计 系统报告的精度", null)

    @Test fun axesComeTogetherFirstThenOneByOne() {
        val choices = RecordChart.choices(xyz + RecordColumn("magnitude", "加速度计 合成值", "m/s²") + accuracy)
        assertEquals(ChoiceLabel.All, choices[0].label)
        assertEquals(listOf(0, 1, 2), choices[0].columns)
        assertEquals(listOf("X", "Y", "Z", "合成值"), choices.drop(1).map { (it.label as ChoiceLabel.Text).text })
        // 精度不画
        assertTrue(choices.none { 4 in it.columns })
    }

    @Test fun columnsWithoutUnitsShowOnlyWhenNothingElseIsThere() {
        val mixed = listOf(RecordColumn("link", "连接状态", null), RecordColumn("rssi", "信号强度", "dBm"), RecordColumn("speed", "速率", "Mbps"))
        assertEquals(listOf(listOf(1), listOf(2)), RecordChart.choices(mixed).map { it.columns })
        // 从头到尾没有读数的不列；全都没有时照常列，图上写「没有读数」
        assertEquals(listOf(listOf(2)), RecordChart.choices(mixed) { it == 1 }.map { it.columns })
        assertEquals(2, RecordChart.choices(mixed) { true }.size)
        assertEquals(listOf(listOf(0)), RecordChart.choices(listOf(RecordColumn("steps", "步数", null))).map { it.columns })
        assertTrue(RecordChart.choices(emptyList()).isEmpty())
    }

    @Test fun severalSourcesGetOneChoiceEach() {
        val light = RecordColumn("illuminance", "光线 照度", "lx")
        val back = RecordColumn("illuminance", "后置照度 照度", "lx")
        val columns = (xyz + accuracy).map { RecordChart.prefixed(0, it) } + RecordChart.prefixed(1, light) + RecordChart.prefixed(2, back)
        assertEquals(columns.size, columns.map { it.key }.toSet().size)
        val vendor = SourceKey.Sensor(65_601, "Back Light", "Vendor", wakeUp = false)
        val choices = RecordChart.choices(columns, listOf(DataSourceId.ACCELEROMETER.key, DataSourceId.LIGHT.key, vendor))
        assertEquals(listOf(listOf(0, 1, 2), listOf(4), listOf(5)), choices.map { it.columns })
        assertEquals(ChoiceLabel.Source(DataSourceId.LIGHT.key), choices[1].label)
        assertEquals(ChoiceLabel.Text("后置照度"), choices[2].label)
        assertTrue(choices.all { it.bridges })
    }

    @Test fun blanksLeftByOtherSourcesDoNotCutTheLine() {
        val s = PreviewDownsampler(bucketCount = 8, columns = 1, initialBucketSeconds = 0.25)
        s.add(0.1, doubleArrayOf(1.0))
        s.add(0.3, doubleArrayOf(Double.NaN))
        s.add(0.6, doubleArrayOf(3.0))
        val p = s.result()
        val bridged = RecordChart.buffer(p, ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = true), TimeWindow(0, 625))
        assertEquals(listOf(1f, 3f), List(bridged.size) { bridged.valueAt(0, it) })
        // 后面没有新读数：接着画到头
        val longer = RecordChart.buffer(p, ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = true), TimeWindow(0, 9000))
        assertEquals(9000L, longer.latestTime)
        assertEquals(3f, longer.valueAt(0, longer.size - 1))
        val cut = RecordChart.buffer(p, ChartChoice(ChoiceLabel.Text(""), listOf(0)), TimeWindow(0, 625))
        assertTrue(cut.valueAt(0, 1).isNaN())
    }

    @Test fun aValueThatDidNotChangeStaysFlatUntilItDoes() {
        val s = PreviewDownsampler(bucketCount = 16, columns = 1, initialBucketSeconds = 1.0)
        s.add(0.5, doubleArrayOf(0.0))
        for (i in 1..8) s.add(i + 0.5, doubleArrayOf(Double.NaN))
        s.add(9.5, doubleArrayOf(500.0))
        val choice = ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = true)
        val b = RecordChart.buffer(s.result(), choice, TimeWindow(0, 9500))
        assertEquals(listOf(500L to 0f, 9499L to 0f, 9500L to 500f), List(b.size) { b.timeAt(it) to b.valueAt(0, it) })
        // 只看中间没有新读数的一段：左右都是平的
        val middle = RecordChart.buffer(s.result(), choice, TimeWindow(3000, 6000))
        assertEquals(listOf(0f, 0f), List(middle.size) { middle.valueAt(0, it) })
        assertEquals(6000L, middle.latestTime)
        // 单独录光线：没有别的数据源的行夹在中间，一样不拉斜线
        val alone = RecordChart.choices(listOf(RecordColumn("illuminance", "照度", "lx")), listOf(DataSourceId.LIGHT.key)).single()
        assertTrue(alone.holds)
        val t = PreviewDownsampler(bucketCount = 16, columns = 1, initialBucketSeconds = 1.0)
        t.add(0.5, doubleArrayOf(0.0))
        t.add(9.5, doubleArrayOf(500.0))
        assertEquals(0f, RecordChart.buffer(t.result(), alone, TimeWindow(0, 9500)).valueAt(0, 1))
    }

    @Test fun aWindowKeepsTheLineUpToBothEdges() {
        val s = PreviewDownsampler(bucketCount = 10, columns = 1, initialBucketSeconds = 1.0)
        repeat(10) { s.add(it + 0.5, doubleArrayOf(it.toDouble())) }
        val b = RecordChart.buffer(s.result(), ChartChoice(ChoiceLabel.Text(""), listOf(0)), TimeWindow(3000, 6000))
        // 左边多给一个窗口外的点，右边正好停在窗口末尾，值按直线取
        assertEquals(2500L, b.timeAt(0))
        assertEquals(6000L, b.latestTime)
        assertEquals(5.5f, b.valueAt(0, b.size - 1), 1e-4f)
        // 窗口里后半段没有读数时右边也停在窗口末尾
        val tail = RecordChart.buffer(s.result(), ChartChoice(ChoiceLabel.Text(""), listOf(0)), TimeWindow(8000, 20_000))
        assertEquals(20_000L, tail.latestTime)
        assertTrue(tail.valueAt(0, tail.size - 1).isNaN())
    }

    @Test fun aWindowLooksTheSameAsWalkingThroughTheWholeRecord() {
        fun cells(b: TimeSeriesBuffer) = List(b.size) { i -> b.timeAt(i) to List(b.lineCount) { line -> b.valueAt(line, i) } }
        val random = Random(11)
        repeat(300) { round ->
            val columns = 1 + round % 3
            val s = PreviewDownsampler(bucketCount = 64, columns = columns, initialBucketSeconds = listOf(0.01, 0.25, 1.0)[round % 3])
            var t = 0.0
            repeat(random.nextInt(1, 200)) {
                // 有密有疏，有的格子空着，有的值不变
                t += if (random.nextInt(8) == 0) random.nextDouble(5.0) else random.nextDouble(0.1)
                s.add(t, DoubleArray(columns) { if (random.nextInt(3) == 0) Double.NaN else random.nextInt(4).toDouble() })
            }
            val p = s.result()
            val total = RecordChart.totalMillis(p)
            val windows = listOf(TimeWindow(0, total), TimeWindow(0, total + 5_000), TimeWindow(total + 10, total + 900)) + List(12) {
                val from = random.nextLong(total)
                TimeWindow(from, from + random.nextLong(1, total + 1))
            }
            for (choice in listOf(false to false, true to false, false to true).map { (bridges, holds) ->
                ChartChoice(ChoiceLabel.Text(""), List(columns) { it }, bridges, holds)
            }) {
                for (window in windows) {
                    assertEquals("第 $round 份 $choice $window", walked(p, choice, window), cells(RecordChart.buffer(p, choice, window)))
                }
            }
        }
    }

    /** 从第一小段走到最后一小段的写法：[RecordChart.buffer] 只看窗口附近的，结果要和它一样。 */
    private fun walked(p: RecordPreview, choice: ChartChoice, window: TimeWindow): List<Pair<Long, List<Float>>> {
        val out = mutableListOf<Pair<Long, List<Float>>>()
        fun at(bucket: Int) = (p.centerSeconds(bucket) * 1000).toLong()
        fun lows(bucket: Int) = choice.columns.map { p.min(it, bucket).toFloat() }
        fun highs(bucket: Int) = choice.columns.map { p.max(it, bucket).toFloat() }
        var before = -1
        var skipped = false
        for (b in 0 until p.usedBuckets) {
            if (!p.hasRows(b)) continue
            if (choice.bridges && choice.columns.all { p.min(it, b).isNaN() }) {
                skipped = true
                continue
            }
            val t = at(b)
            val hold = before >= 0 && (skipped || choice.holds) && t - at(before) >= 1_000
            skipped = false
            if (t < window.start) {
                before = b
                continue
            }
            if (t > window.end) {
                if (before < 0) break
                val left = highs(before)
                val right = lows(b)
                val part = (window.end - at(before)).toFloat() / (t - at(before))
                if (out.isEmpty()) out += at(before) to left
                out += window.end to left.indices.map { if (hold) left[it] else left[it] + (right[it] - left[it]) * part }
                return out
            }
            if (before >= 0 && out.isEmpty()) out += at(before) to highs(before)
            if (hold) out += t - 1 to highs(before)
            out += t to lows(b)
            if (lows(b) != highs(b)) out += t to highs(b)
            before = b
        }
        val last = out.lastOrNull() ?: return out
        if (last.first < window.end) out += window.end to if (choice.bridges || choice.holds) last.second else last.second.map { Float.NaN }
        return out
    }

    @Test fun zoomKeepsTheMomentUnderTheFingersAndStaysInside() {
        val total = 100_000L
        val whole = TimeWindow(0, total)
        val z = whole.zoomed(total, 2f, 0.25f, 0f)
        assertEquals(TimeWindow(12_500, 62_500), z)
        // 往右拖：看更早的
        assertEquals(TimeWindow(7_500, 57_500), z.zoomed(total, 1f, 0.5f, 0.1f))
        assertEquals(TimeWindow(0, 50_000), z.zoomed(total, 1f, 0.5f, 5f))
        assertEquals(TimeWindow(50_000, 100_000), z.zoomed(total, 1f, 0.5f, -5f))
        assertEquals(whole, z.zoomed(total, 0.01f, 0.9f, 0f))
        assertEquals(TimeWindow.MIN_MILLIS, z.zoomed(total, 1e6f, 0.5f, 0f).length)
        // 整段比最短的还短：不动
        assertEquals(TimeWindow(0, 200), TimeWindow(0, 200).zoomed(200, 3f, 0.5f, 0.2f))
    }

    @Test fun ticksShowTenthsOnlyWhenZoomedIn() {
        assertEquals(listOf("0:00", "0:21", "0:42"), RecordChart.ticks(TimeWindow(0, 42_000), 3))
        assertEquals(listOf("1:00.0", "1:00.5", "1:01.0"), RecordChart.ticks(TimeWindow(60_000, 61_000), 3))
    }

    @Test fun defaultTitlesLoseTheirTime() {
        val title = RecordTitles.default("气压计、光线", 1_760_000_000_000, ZoneId.of("UTC"))
        assertEquals("气压计、光线", RecordTitles.withoutTime(title))
        assertEquals("楼下的车流", RecordTitles.withoutTime("楼下的车流"))
        assertEquals("12月3日 14:20", RecordTitles.withoutTime("12月3日 14:20"))
    }

    @Test fun microphoneIntervalAveragesEnergyAndKeepsThePeak() {
        val w = MicWindow()
        w.add(doubleArrayOf(-20.0, -10.0, 0.0, 0.0, 1.0))
        w.add(doubleArrayOf(Double.NaN, Double.NaN, 1.0, 1.0, 1.0))
        val out = DoubleArray(6) { Double.NaN }
        w.take(out, 1)
        assertEquals(-23.01, out[1], 0.01)
        assertEquals(-10.0, out[2], 0.0)
        assertEquals(0.0, out[3], 0.0)
        assertEquals(1.0, out[4], 0.0)
        // 下一段没有声音帧：全是空的
        val next = DoubleArray(5) { Double.NaN }
        w.take(next, 0)
        assertTrue(next.all { it.isNaN() })
    }
}
