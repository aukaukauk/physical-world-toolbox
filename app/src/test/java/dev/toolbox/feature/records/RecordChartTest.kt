package dev.toolbox.feature.records

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordGap
import dev.toolbox.core.record.RecordTitles
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.nearestIndex
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(listOf(listOf(2)), RecordChart.choices(mixed, empty = { it == 1 }).map { it.columns })
        assertEquals(2, RecordChart.choices(mixed, empty = { true }).size)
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
        // 录的是工具的读数，写工具的名字
        val named = RecordChart.choices(columns, listOf(DataSourceId.ACCELEROMETER.key, DataSourceId.LIGHT.key, vendor), tools = listOf(ToolId.G_METER, null, null))
        assertEquals(ChoiceLabel.Tool(ToolId.G_METER), named[0].label)
        assertEquals(ChoiceLabel.Source(DataSourceId.LIGHT.key), named[1].label)
        // 断开过的各归各的
        val gaps = listOf(RecordGap(1, 10, 20), RecordGap(0, 30), RecordGap(1, 40, 50))
        assertEquals(
            listOf(listOf(gaps[1]), listOf(gaps[0], gaps[2]), emptyList()),
            RecordChart.choices(columns, listOf(DataSourceId.ACCELEROMETER.key, DataSourceId.LIGHT.key, vendor), gaps).map { it.gaps },
        )
        assertTrue(RecordChart.choices(xyz, listOf(DataSourceId.ACCELEROMETER.key), listOf(RecordGap(0, 10, 20))).all { it.gaps.size == 1 })
    }

    @Test fun mixedSpeedDistinguishesMissingFixesFromInterleavedPressure() {
        val speed = ToolRows.SPEED.map { RecordChart.prefixed(0, it) }
        val pressure = RecordChart.prefixed(1, RecordColumn("hpa", "气压", "hPa"))
        val keys = listOf(DataSourceId.GNSS.key, DataSourceId.PRESSURE.key)
        val choice = RecordChart.choices(speed + pressure, keys).first()
        assertEquals(speed.lastIndex, choice.segment)
        val missing = Double.NaN
        fun series(signal: Double, next: Double): List<Pair<Long, Float>> {
            val s = PreviewDownsampler(128, speed.size + 1, 0.1)
            fun add(t: Double, v: Double, seq: Double) {
                val row = DoubleArray(speed.size + 1) { missing }
                row[0] = v
                row[speed.lastIndex] = seq
                row[row.lastIndex] = 1000.0
                s.add(t, row)
            }
            add(1.0, 3.0, 1.0)
            add(3.0, missing, signal)
            add(6.0, 9.0, next)
            val buf = RecordChart.buffer(s.result(), choice, TimeWindow(0, 6050))
            return List(buf.size) { buf.timeAt(it) to buf.valueAt(0, it) }
        }
        // 没有速度事件，仍保留原有跨行行为。明确报空，或同一窗口里断开又恢复，都不能延续旧速度。
        assertTrue(series(missing, 1.0).contains(6049L to 3f))
        for (gap in listOf(series(0.0, 2.0), series(missing, 2.0))) {
            assertTrue(gap.any { it.second.isNaN() && it.first in 1051..6049 })
            assertFalse(gap.contains(6049L to 3f))
            assertEquals(listOf(3f, 9f), gap.map { it.second }.filter { it.isFinite() })
        }
    }

    @Test fun segmentsSeparateReferencesEvenAtCoarseZoomAndClippedEdges() {
        val current = RecordChart.choices(ToolRows.GYRO_ANGLE).single()
        val old = RecordChart.choices(ToolRows.GYRO_ANGLE.take(1)).single()
        assertEquals(1, current.segment)
        assertEquals(null, old.segment)
        val s = PreviewDownsampler(128, 2, 1.0)
        s.add(1.1, doubleArrayOf(90.0, 1.0))
        s.add(4.1, doubleArrayOf(0.0, 2.0))
        s.add(4.2, doubleArrayOf(40.0, 3.0))
        val p = s.result()
        val b = RecordChart.buffer(p, current, TimeWindow(0, 4500))
        val ys = List(b.size) { b.valueAt(0, it) }
        assertEquals(listOf(90f, 0f, 40f), ys.filter { it.isFinite() })
        assertTrue(ys.zipWithNext().none { (a, z) -> a.isFinite() && z.isFinite() })
        val clipped = RecordChart.buffer(p, current, TimeWindow(0, 3000))
        assertTrue(clipped.valueAt(0, clipped.size - 1).isNaN())
        val legacy = RecordChart.buffer(p, old, TimeWindow(0, 3000))
        assertTrue(legacy.valueAt(0, legacy.size - 1).isFinite())
    }

    @Test fun saturatedMillisecondTimestampsStillAllocateSpaceForEveryBucket() {
        val sampler = PreviewDownsampler(64, 1, 1e15)
        repeat(16) { i -> sampler.add(i * 1e15, doubleArrayOf(i.toDouble())) }
        val preview = sampler.result()
        val window = TimeWindow(0, RecordChart.totalMillis(preview))
        assertEquals(Long.MAX_VALUE, window.end)
        val b = RecordChart.buffer(preview, ChartChoice(ChoiceLabel.All, listOf(0)), window)
        assertEquals(16, b.size)
        assertEquals(Long.MAX_VALUE, b.latestTime)
        val ticks = RecordChart.ticks(window, 5)
        assertEquals(5, ticks.distinct().size)
        assertEquals(RecordChart.clock(Long.MAX_VALUE, Long.MAX_VALUE / 4), ticks.last())
    }

    @Test fun oneRowPerBucketPreservesColumnOrderNonFiniteValuesAndSignedZero() {
        val s = PreviewDownsampler(64, 3, 1.0)
        repeat(64) { i -> s.add(i.toDouble(), doubleArrayOf(i.toDouble(), -0.0, Double.NaN)) }
        val preview = s.result()
        val b = RecordChart.buffer(preview, ChartChoice(ChoiceLabel.All, listOf(2, 0, 1)), TimeWindow(0, 63_500))
        assertEquals(64, b.capacity)
        assertEquals(64, b.size)
        for (i in 0 until b.size) {
            assertEquals(500L + 1000L * i, b.timeAt(i))
            assertTrue(b.valueAt(0, i).isNaN())
            assertEquals(i.toFloat(), b.valueAt(1, i))
            assertEquals((-0f).toRawBits(), b.valueAt(2, i).toRawBits())
        }
    }

    @Test fun oneEmptyBucketAndOneDoubleBucketStillKeepBothExtremes() {
        val s = PreviewDownsampler(8, 1, 1.0)
        s.add(0.0, doubleArrayOf(1.0))
        s.add(0.1, doubleArrayOf(-3.0))
        s.add(2.0, doubleArrayOf(9.0))
        val b = RecordChart.buffer(s.result(), ChartChoice(ChoiceLabel.All, listOf(0)), TimeWindow(0, 2500))
        assertEquals(listOf(500L, 500L, 2500L), List(b.size, b::timeAt))
        assertEquals(listOf(1f, -3f, 9f), List(b.size) { b.valueAt(0, it) })
    }

    @Test fun aGapCanCutTwoAdjacentPairsAtTheHalfBucketBoundary() {
        val s = PreviewDownsampler(64, 1, 1.0)
        repeat(64) { i ->
            s.add(i.toDouble(), doubleArrayOf(-1.0))
            s.add(i + 0.1, doubleArrayOf(1.0))
            s.add(i + 0.2, doubleArrayOf(0.0))
        }
        val gaps = List(16) { i -> RecordGap(0, 1000L + i * 4000, 2010L + i * 4000) }
        val b = RecordChart.buffer(s.result(), ChartChoice(ChoiceLabel.All, listOf(0), gaps = gaps), TimeWindow(0, 63500))
        assertEquals(32, (0 until b.size).count { b.valueAt(0, it).isNaN() })
        assertEquals(128 + 3 * 32, b.size)
        assertEquals(b.size, b.capacity)
    }

    @Test fun theLineBreaksWhereTheSourceWasLost() {
        fun cells(b: TimeSeriesBuffer) = List(b.size) { b.timeAt(it) to b.valueAt(0, it) }
        fun choice(vararg gaps: RecordGap) = ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = true, gaps = gaps.toList())
        val s = PreviewDownsampler(bucketCount = 32, columns = 1, initialBucketSeconds = 1.0)
        s.add(0.5, doubleArrayOf(5.0))
        for (i in 1..8) s.add(i + 0.5, doubleArrayOf(Double.NaN))
        s.add(9.5, doubleArrayOf(7.0))
        for (i in 10..14) s.add(i + 0.5, doubleArrayOf(Double.NaN))
        val p = s.result()
        // 断之前没变，画到断的那一刻；好了以后从新读数接着画，后面没变的画到头
        val broken = choice(RecordGap(0, 4_000, 8_000))
        assertEquals(
            listOf(500L to 5f, 4_000L to 5f, 4_000L to Float.NaN, 9_500L to 7f, 14_500L to 7f), cells(RecordChart.buffer(p, broken, TimeWindow(0, 14_500))),
        )
        // 只看断着的一段：左边进来的线到断的那一刻为止
        assertEquals(listOf(500L to 5f, 4_000L to 5f, 6_000L to Float.NaN), cells(RecordChart.buffer(p, broken, TimeWindow(3_000, 6_000))))
        // 窗口在断之前就到头了：还是平的
        assertEquals(listOf(500L to 5f, 3_000L to 5f), cells(RecordChart.buffer(p, broken, TimeWindow(1_000, 3_000))))
        // 到录制结束都没好
        assertEquals(
            listOf(500L to 5f, 9_499L to 5f, 9_500L to 7f, 12_000L to 7f, 14_500L to Float.NaN),
            cells(RecordChart.buffer(p, choice(RecordGap(0, 12_000)), TimeWindow(0, 14_500))),
        )
        // 只看最后一个读数之后的一段：没变，平着过来；断在这一段里的画到断的那一刻，早就断了的没有读数
        assertEquals(listOf(9_500L to 7f, 14_000L to 7f), cells(RecordChart.buffer(p, broken, TimeWindow(11_000, 14_000))))
        val ended = choice(RecordGap(0, 12_000))
        assertEquals(listOf(9_500L to 7f, 12_000L to 7f, 14_000L to Float.NaN), cells(RecordChart.buffer(p, ended, TimeWindow(11_000, 14_000))))
        assertEquals(emptyList<Pair<Long, Float>>(), cells(RecordChart.buffer(p, ended, TimeWindow(12_500, 14_000))))
        // 窗口停在刚断开的地方，也从断的那一刻起就没有线
        assertEquals(listOf(9_500L to 7f, 12_000L to 7f, 12_100L to Float.NaN), cells(RecordChart.buffer(p, ended, TimeWindow(11_000, 12_100))))
        // 太短的、不在这两个读数之间的不断
        val whole = cells(RecordChart.buffer(p, choice(), TimeWindow(0, 14_500)))
        assertEquals(whole, cells(RecordChart.buffer(p, choice(RecordGap(0, 4_000, 4_300)), TimeWindow(0, 14_500))))
        assertEquals(whole, cells(RecordChart.buffer(p, choice(RecordGap(0, 100, 600), RecordGap(0, 9_200, 9_700)), TimeWindow(0, 14_500))))
    }

    /** 单独录的，断开以后再没有行：窗口右边刚过断开的那一刻，线也停在那一刻，拖过去就没有线。 */
    @Test fun theLineStopsAtTheLossHoweverCloseTheWindowEnds() {
        fun cells(b: TimeSeriesBuffer) = List(b.size) { b.timeAt(it) to b.valueAt(0, it) }
        val s = PreviewDownsampler(bucketCount = 32, columns = 1, initialBucketSeconds = 1.0)
        s.add(0.5, doubleArrayOf(5.0))
        s.add(9.5, doubleArrayOf(7.0))
        val p = s.result()
        val ended = ChartChoice(ChoiceLabel.Text(""), listOf(0), holds = true, gaps = listOf(RecordGap(0, 12_000)))
        assertEquals(listOf(9_500L to 7f, 12_000L to 7f, 12_001L to Float.NaN), cells(RecordChart.buffer(p, ended, TimeWindow(11_000, 12_001))))
        assertEquals(listOf(9_500L to 7f, 12_000L to 7f), cells(RecordChart.buffer(p, ended, TimeWindow(11_000, 12_000))))
        assertEquals(emptyList<Pair<Long, Float>>(), cells(RecordChart.buffer(p, ended, TimeWindow(12_000, 12_300))))
    }

    /** 关灯那一下一小段里就变了好几次：以后没变，线停在最后那个值上，不停在这一小段的最高上。断开之前也一样。 */
    @Test fun theLineStaysAtTheValueThatCameLast() {
        fun cells(b: TimeSeriesBuffer) = List(b.size) { b.timeAt(it) to b.valueAt(0, it) }
        val s = PreviewDownsampler(bucketCount = 32, columns = 1, initialBucketSeconds = 1.0)
        s.add(0.5, doubleArrayOf(300.0))
        listOf(310.0, 120.0, 6.0, 0.0).forEachIndexed { i, v -> s.add(4.1 + i * 0.2, doubleArrayOf(v)) }
        s.add(9.5, doubleArrayOf(20.0))
        s.add(9.6, doubleArrayOf(4.0))
        val p = s.result()
        // 最低的放在后面：线从它接着画，手指按在左边一点还读得到最高的
        val off = listOf(4_500L to 310f, 4_500L to 0f)
        for (bridges in listOf(false, true)) {
            val light = ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = bridges, holds = true)
            assertEquals(
                listOf(500L to 300f, 4_499L to 300f) + off + listOf(9_499L to 0f, 9_500L to 20f, 9_500L to 4f, 60_000L to 4f),
                cells(RecordChart.buffer(p, light, TimeWindow(0, 60_000))),
            )
            // 放大看中间、看最后
            assertEquals(listOf(4_500L to 0f, 7_000L to 0f), cells(RecordChart.buffer(p, light, TimeWindow(5_000, 7_000))))
            assertEquals(listOf(9_500L to 4f, 40_000L to 4f), cells(RecordChart.buffer(p, light, TimeWindow(30_000, 40_000))))
            val broken = light.copy(gaps = listOf(RecordGap(0, 7_000, 9_000), RecordGap(0, 20_000)))
            assertEquals(
                listOf(500L to 300f, 4_499L to 300f) + off + listOf(
                    7_000L to 0f, 7_000L to Float.NaN, 9_500L to 20f, 9_500L to 4f, 20_000L to 4f, 60_000L to Float.NaN,
                ),
                cells(RecordChart.buffer(p, broken, TimeWindow(0, 60_000))),
            )
        }
    }

    /** 隔一段记一次的：断开前收到的最后一个读数，到点才写，时刻落在断开的那一段里。线接着画到它，在它后面断开。 */
    @Test fun theLastReadingBeforeALossStaysOnTheLine() {
        fun cells(b: TimeSeriesBuffer) = List(b.size) { b.timeAt(it) to b.valueAt(0, it) }
        val s = PreviewDownsampler(bucketCount = 64, columns = 1, initialBucketSeconds = 0.1)
        s.add(1.05, doubleArrayOf(1.0))
        s.add(2.05, doubleArrayOf(2.0))
        s.add(5.05, doubleArrayOf(3.0))
        val p = s.result()
        for (bridges in listOf(false, true)) {
            fun choice(gap: RecordGap) = ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = bridges, gaps = listOf(gap))
            assertEquals(
                listOf(1_050L to 1f, 2_050L to 2f, 2_050L to 2f, 2_050L to Float.NaN, 5_050L to 3f),
                cells(RecordChart.buffer(p, choice(RecordGap(0, 1_500, 4_800)), TimeWindow(0, 5_050))),
            )
            // 断在中间、两边的行都不在里面的，照旧在断的那一刻断开
            assertEquals(
                listOf(1_050L to 1f, 2_050L to 2f, 3_000L to 2f, 3_000L to Float.NaN, 5_050L to 3f),
                cells(RecordChart.buffer(p, choice(RecordGap(0, 3_000, 4_800)), TimeWindow(0, 5_050))),
            )
        }
    }

    /** 每条都记的：好了以后的第一条并进了早几毫秒的一行。断开的那一段照样空着，后面也照样有线。 */
    @Test fun theRowThatStartsJustBeforeTheSourceIsBackEndsTheGap() {
        val s = PreviewDownsampler(bucketCount = 1_024, columns = 1, initialBucketSeconds = 0.01)
        s.add(0.0, doubleArrayOf(5.0))
        for (i in 1..150) s.add(i * 0.016, doubleArrayOf(if (i == 125) 5.0 else Double.NaN)) // 第 125 行在 2 秒
        val choice = ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges = true, gaps = listOf(RecordGap(0, 1_000, 2_009)))
        val b = RecordChart.buffer(s.result(), choice, TimeWindow(0, 2_400))
        assertEquals(
            listOf(5L to 5f, 1_000L to 5f, 1_000L to Float.NaN, 2_005L to 5f, 2_400L to 5f), List(b.size) { b.timeAt(it) to b.valueAt(0, it) },
        )
    }

    @Test fun onChangeRecordingsAreDrawnUntilTheEnd() {
        val s = PreviewDownsampler(bucketCount = 64, columns = 1, initialBucketSeconds = 0.1)
        s.add(1.05, doubleArrayOf(5.0))
        val p = s.result()
        fun choices(vararg keys: DataSourceId) = RecordChart.choices(
            if (keys.size == 1) listOf(RecordColumn("v", "读数", "lx")) else keys.indices.map { RecordChart.prefixed(it, RecordColumn("v", "读数", "lx")) },
            keys.map { it.key },
        )
        // 光线、蜂窝单独录，或者一起录：最后一次变化以后一直没变，画到录完
        for (some in listOf(choices(DataSourceId.LIGHT), choices(DataSourceId.CELLULAR), choices(DataSourceId.LIGHT, DataSourceId.CELLULAR))) {
            assertEquals(60_000L, RecordChart.wholeMillis(p, some, 60_000))
            val b = RecordChart.buffer(p, some[0], TimeWindow(0, 60_000))
            assertEquals(listOf(1_050L to 5f, 60_000L to 5f), List(b.size) { b.timeAt(it) to b.valueAt(0, it) })
            // 没有正常结束、系统时间往回拨过的，画到最后一行
            assertEquals(1_050L, RecordChart.wholeMillis(p, some, null))
            assertEquals(1_050L, RecordChart.wholeMillis(p, some, 300))
        }
        // 一直在报的画满到最后一行，右边不留空
        assertEquals(1_050L, RecordChart.wholeMillis(p, choices(DataSourceId.PRESSURE), 60_000))
    }

    /** 断开的地方再多，也不会装不下、时间不会倒着走，最低最高一个不少。 */
    /** 一小段里的最低、最高挤在同一个时刻：手指按在左边一点、右边一点，两个都读得到。灯灭的那一段也是。 */
    @Test fun bothEndsOfABucketCanBeReadByTouch() {
        for (values in listOf(listOf(100.0, 310.0, 5.0), listOf(100.0, 5.0, 310.0))) {
            val s = PreviewDownsampler(bucketCount = 32, columns = 1, initialBucketSeconds = 1.0)
            values.forEachIndexed { i, v -> s.add(4.1 + i * 0.2, doubleArrayOf(v)) }
            s.add(9.5, doubleArrayOf(20.0))
            for (holds in listOf(false, true)) {
                val b = RecordChart.buffer(s.result(), ChartChoice(ChoiceLabel.Text(""), listOf(0), holds = holds), TimeWindow(0, 10_000))
                assertEquals(setOf(5f, 310f), listOf(4_400L, 4_600L).map { b.valueAt(0, nearestIndex(b, it)) }.toSet())
            }
        }
    }

    @Test fun gapsNeverLoseReadingsOrTurnTimeBack() {
        val random = Random(5)
        repeat(300) { round ->
            val s = PreviewDownsampler(bucketCount = 64, columns = 1, initialBucketSeconds = listOf(0.01, 0.25, 1.0)[round % 3])
            var t = 0.0
            repeat(random.nextInt(1, 200)) {
                t += if (random.nextInt(8) == 0) random.nextDouble(5.0) else random.nextDouble(0.1)
                s.add(t, doubleArrayOf(if (random.nextInt(3) == 0) Double.NaN else random.nextInt(4).toDouble()))
            }
            val p = s.result()
            val total = RecordChart.totalMillis(p)
            var at = 0L
            val gaps = List(random.nextInt(1, 40)) {
                val from = at + random.nextLong(total / 10 + 1)
                at = from + random.nextLong(total / 10 + 1)
                RecordGap(0, from, at)
            } + if (random.nextBoolean()) listOf(RecordGap(0, at + 1)) else emptyList()
            for ((bridges, holds) in listOf(false to false, true to false, false to true)) {
                val whole = ChartChoice(ChoiceLabel.Text(""), listOf(0), bridges, holds)
                for (window in listOf(TimeWindow(0, total), TimeWindow(0, total + 5_000)) + List(8) { random.nextLong(total).let { TimeWindow(it, it + random.nextLong(1, total + 1)) } }) {
                    val b = RecordChart.buffer(p, whole.copy(gaps = gaps), window)
                    val plain = RecordChart.buffer(p, whole, window)
                    val times = List(b.size) { b.timeAt(it) }
                    assertEquals("第 $round 份 $window", times.sorted(), times)
                    if (plain.size > 0 && b.size == 0) {
                        // 一条线都没有：最后一个读数在窗口左边，那以后、窗口之前就断了
                        val lastReading = plain.timeAt(0)
                        assertTrue(lastReading < window.start && (0 until plain.size - 1).all { plain.timeAt(it) == lastReading })
                        assertTrue(gaps.any { (it.toMillis ?: window.end) > lastReading && it.fromMillis <= window.start })
                        continue
                    }
                    if (plain.size > 0) assertEquals(plain.latestTime, b.latestTime)
                    fun readings(buffer: TimeSeriesBuffer) = List(buffer.size) { buffer.timeAt(it) to buffer.valueAt(0, it) }
                        .filter { (time, value) -> !value.isNaN() && time < window.end && (0 until p.usedBuckets).any { p.hasRows(it) && (p.centerSeconds(it) * 1000).toLong() == time } }
                        .toSet()
                    assertTrue("第 $round 份 $window", readings(b).containsAll(readings(plain)))
                }
            }
        }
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
        // 和蜂窝这种也是变了才报的一起录，中间同样一行都没有
        val two = listOf(RecordColumn("illuminance", "光线 照度", "lx"), RecordColumn("rsrp", "蜂窝 信号强度", "dBm")).mapIndexed(RecordChart::prefixed)
        val together = RecordChart.choices(two, listOf(DataSourceId.LIGHT.key, DataSourceId.CELLULAR.key))
        assertTrue(together.all { it.holds })
        val both = RecordChart.buffer(t.result(), together[0], TimeWindow(0, 9500))
        assertEquals(listOf(500L to 0f, 9499L to 0f, 9500L to 500f), List(both.size) { both.timeAt(it) to both.valueAt(0, it) })
    }

    /** 厂商私有的传感器是不是变了才报，问手机才知道。 */
    @Test fun theSensorItselfSaysWhetherItReportsOnChange() {
        val back = SourceKey.Sensor(65_601, "Back Light", "Vendor", wakeUp = false)
        fun entry(mode: ReportingMode) = SensorEntry(
            back, 65_601, "vendor.back_light", "Back Light", "Vendor", null, isVendorPrivate = true, mode, isWakeUp = false, hasWakeUpVariant = false,
            isDefault = true, SensorHardwareInfo("Back Light", "Vendor", 1, 60_000f, 1f, 0.1f, 0, mode, false, 16_667, 65_601, "vendor.back_light"),
        )
        assertTrue(RecordChart.reportsOnChange(back, entry(ReportingMode.ON_CHANGE)))
        assertFalse(RecordChart.reportsOnChange(back, entry(ReportingMode.CONTINUOUS)))
        assertFalse(RecordChart.reportsOnChange(DataSourceId.LIGHT.key, entry(ReportingMode.CONTINUOUS)))
        // 手机上没有它：常见的几个照样认得
        assertFalse(RecordChart.reportsOnChange(back))
        assertTrue(RecordChart.reportsOnChange(DataSourceId.LIGHT.key))
        val columns = listOf(RecordColumn("x", "X", "lx"), RecordColumn("y", "Y", "lx"), RecordColumn("z", "Z", "lx"))
        assertTrue(RecordChart.choices(columns, listOf(back), onChange = { it == back }).all { it.holds })
        assertTrue(RecordChart.choices(columns, listOf(back)).none { it.holds })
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
        fun lasts(bucket: Int) = choice.columns.map { p.last(it, bucket) }
        fun first(bucket: Int) = if (lasts(bucket) == lows(bucket)) highs(bucket) else lows(bucket)
        fun second(bucket: Int) = if (lasts(bucket) == lows(bucket)) lows(bucket) else highs(bucket)
        fun stay(bucket: Int, time: Long) {
            if (lasts(bucket) != second(bucket)) out += at(bucket) to lasts(bucket)
            out += time to lasts(bucket)
        }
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
                val left = second(before)
                val right = first(b)
                val part = (window.end - at(before)).toFloat() / (t - at(before))
                if (out.isEmpty()) out += at(before) to left
                if (hold) stay(before, window.end) else out += window.end to left.indices.map { left[it] + (right[it] - left[it]) * part }
                return out
            }
            if (before >= 0 && out.isEmpty()) out += at(before) to second(before)
            if (hold) stay(before, t - 1)
            out += t to first(b)
            if (lows(b) != highs(b)) out += t to second(b)
            before = b
        }
        // 后面再没有读数了：没变的从最后一个读数平着过来
        val goesOn = choice.bridges || choice.holds
        if (out.isEmpty() && before >= 0 && goesOn) out += at(before) to second(before)
        if (out.isEmpty() || at(before) >= window.end) return out
        if (goesOn) stay(before, window.end) else out += window.end to choice.columns.map { Float.NaN }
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
