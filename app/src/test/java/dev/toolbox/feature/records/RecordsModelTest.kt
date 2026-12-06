package dev.toolbox.feature.records

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecordTime
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordsModelTest {
    private val zone = ZoneOffset.ofHours(8)
    private val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()
    private val columns = listOf(RecordColumn("laf", "A 计权声级 LAF", "dB(A)"), RecordColumn("user_offset", "校准偏移", "dB"))

    private fun meta(
        id: String,
        startedAgoMillis: Long,
        durationMillis: Long?,
        complete: Boolean,
        reason: RecordStopReason?,
        tool: ToolId? = ToolId.SOUND_LEVEL,
        bytes: Long = 125_000,
        rows: Long = 6_650,
    ) = RecordMeta(
        id = id,
        tool = tool,
        sourceKey = null,
        title = "标题 $id",
        startedAtEpochMillis = now - startedAgoMillis,
        endedAtEpochMillis = durationMillis?.let { now - startedAgoMillis + it },
        columns = columns,
        rowCount = rows,
        fileBytes = bytes,
        complete = complete,
        stopReason = reason,
    )

    @Test fun listRowsShowStatusDurationSizeAndCategory() {
        val metas = listOf(
            meta("live", 42_000, null, complete = false, reason = null),
            meta("done", 3_600_000, 133_000, complete = true, reason = RecordStopReason.USER),
            meta("cut", 2 * 86_400_000L, null, complete = false, reason = RecordStopReason.INTERRUPTED, tool = null, bytes = 999),
            meta("big", 3_000_000, 21_720_000, complete = true, reason = RecordStopReason.SIZE_LIMIT, bytes = 200_000_000),
        )
        val tab = RecordsModel.tab(metas, now, zone)
        assertEquals("200 MB", tab.totalBytesText)
        val (live, done, cut, big) = tab.items
        assertEquals(RecordStatus.RECORDING, live.status)
        assertEquals("0:42", live.durationText) // 正在录：到现在的时长
        assertEquals(Category.SOUND, live.category)
        assertEquals(RecordTime.Kind.TODAY, live.time.kind)
        assertEquals("19:59", live.time.clock)

        assertEquals(RecordStatus.COMPLETE, done.status)
        assertEquals("2:13", done.durationText)
        assertEquals("125 KB", done.sizeText)
        assertEquals("6,650", done.rowsText)
        assertEquals("标题 done", done.title)

        assertEquals(RecordStatus.INTERRUPTED, cut.status)
        assertNull(cut.durationText) // 不知道结束时间
        assertNull(cut.category)
        assertEquals(RecordTime.Kind.THIS_YEAR, cut.time.kind)
        assertEquals("999 B", cut.sizeText)

        assertEquals(RecordStatus.LIMITED, big.status)
        assertEquals("6:02:00", big.durationText)
    }

    @Test fun emptyStoreIsAnEmptyReadyTab() {
        val tab = RecordsModel.tab(emptyList(), now, zone)
        assertTrue(tab.items.isEmpty())
        assertEquals("0 B", tab.totalBytesText)
    }

    @Test fun detailMapsEndReasonsAndWhatCanBeDone() {
        val done = RecordDetails.of(meta("a", 60_000, 30_000, true, RecordStopReason.USER), now, zone)
        assertNull(done.endReason)
        assertTrue(done.canExport)
        assertTrue(done.toolOpenable) // 声级计已经做好
        assertEquals("0:30", done.durationText)
        assertEquals(columns, done.columns)

        val live = RecordDetails.of(meta("b", 5_000, null, false, null), now, zone)
        assertEquals(EndReason.RECORDING, live.endReason)
        assertFalse(live.canExport)
        assertEquals("0:05", live.durationText)

        val cut = RecordDetails.of(meta("c", 5_000, null, false, RecordStopReason.INTERRUPTED), now, zone)
        assertEquals(EndReason.INTERRUPTED, cut.endReason)
        assertTrue(cut.canExport) // 没正常结束也能看、能导出
        assertNull(cut.durationText)

        val failed = RecordDetails.of(meta("d", 5_000, null, false, RecordStopReason.WRITE_ERROR), now, zone)
        assertEquals(EndReason.WRITE_ERROR, failed.endReason)
        assertTrue(failed.canExport)

        fun limited(r: RecordStopReason) = RecordDetails.of(meta("e", 5_000, 1_000, true, r), now, zone).endReason
        assertEquals(EndReason.ROW_LIMIT, limited(RecordStopReason.ROW_LIMIT))
        assertEquals(EndReason.SIZE_LIMIT, limited(RecordStopReason.SIZE_LIMIT))
        assertEquals(EndReason.BUFFER_LIMIT, limited(RecordStopReason.BUFFER_LIMIT))

        val unknown = RecordDetails.of(meta("f", 5_000, 1_000, true, RecordStopReason.USER, tool = null), now, zone)
        assertFalse(unknown.toolOpenable)
        assertNull(unknown.category)
    }

    @Test fun renameInputIsCleaned() {
        assertNull(RecordDetails.cleanTitle("   "))
        assertNull(RecordDetails.cleanTitle(""))
        assertEquals("楼下 车流", RecordDetails.cleanTitle("  楼下\n车流 "))
        val long = "🔬".repeat(100)
        val cleaned = RecordDetails.cleanTitle(long)!!
        assertEquals(RecordDetails.MAX_TITLE.toLong(), cleaned.codePoints().count())
    }

    @Test fun flatLinesGetAReadableFixedRange() {
        assertEquals(-1f to 1f, RecordDetails.flatRange(0.0 to 0.0))
        assertEquals(90f to 110f, RecordDetails.flatRange(100.0 to 100.0))
        assertNull(RecordDetails.flatRange(28.0 to 30.1))
        assertNull(RecordDetails.flatRange(0.0 to 0.01))
    }

    @Test fun openLabelsSpaceLatinNames() {
        assertTrue(RecordDetails.openLabelNeedsSpace("G 值仪表"))
        assertTrue(RecordDetails.openLabelNeedsSpace("Wi-Fi"))
        assertTrue(RecordDetails.openLabelNeedsSpace("GNSS 原始观测量"))
        assertTrue(RecordDetails.openLabelNeedsSpace("qti.sensor.amd_lite"))
        assertFalse(RecordDetails.openLabelNeedsSpace("声级计"))
        assertFalse(RecordDetails.openLabelNeedsSpace(""))
    }

    @Test fun titlesOnlyBreakAtSpaces() {
        val j = RecordDetails.WORD_JOINER
        assertEquals("海${j}拔${j}与${j}气${j}压${j}趋${j}势 1${j}2${j}月${j}3${j}日 1${j}4${j}:${j}2${j}0",
            RecordDetails.keepWordsTogether("海拔与气压趋势 12月3日 14:20"))
        assertEquals("", RecordDetails.keepWordsTogether(""))
        assertEquals("a  b", RecordDetails.keepWordsTogether("a  b"))
        // 表情（代理对）不会被拆开
        assertEquals("🔬${j}x", RecordDetails.keepWordsTogether("🔬x"))
        // 太长的段不连
        val long = "这是一个用户自己起的很长很长的标题"
        assertEquals(long, RecordDetails.keepWordsTogether(long))
        // 去掉连接符就是原来的标题
        val t = "GNSS 原始观测量 12月4日 02:04"
        assertEquals(t, RecordDetails.keepWordsTogether(t).replace(j.toString(), ""))
        // 太长的段在「.」后面可以断开（点隔开的每一部分不长时「_」后面不断），后面的日期和钟点照样连着
        assertTrue(
            RecordDetails.keepWordsTogether("qti.sensor.amd_lite 12月3日 14:20")
                .startsWith("qti.\u200Bsensor.\u200Bamd_lite 1${j}2${j}月"),
        )
        // 点隔开的某一部分自己就太长时，这一部分在「_」后面也能断
        assertEquals("a.\u200Bb.\u200Bbinned_\u200Bbrightness", RecordDetails.keepWordsTogether("a.b.binned_brightness"))
        // 没有「.」的长段在「_」后面断
        assertEquals("lsm6dso_\u200Baccelerometer", RecordDetails.keepWordsTogether("lsm6dso_accelerometer"))
    }

    @Test fun timesAndSizesStayOnOneLine() {
        val j = RecordDetails.WORD_JOINER
        assertEquals("昨${j}天\u00A01${j}4${j}:${j}2${j}0", RecordDetails.noBreak("昨天 14:20"))
        assertEquals("9${j}6${j}3\u00A0B", RecordDetails.noBreak("963 B"))
        // 往年的日期和钟点之间留普通空格，只能在那里断开
        val earlier = "2026年11月30日 14:20"
        val shown = RecordDetails.noBreak(earlier, breakBetweenParts = true)
        assertEquals(earlier, shown.replace(j.toString(), ""))
        assertFalse(shown.contains('\u00A0'))
        // 日期、钟点各自照样连着
        assertEquals("2${j}0${j}2${j}6${j}年${j}1${j}1${j}月${j}3${j}0${j}日 1${j}4${j}:${j}2${j}0", shown)
    }

    @Test fun flatLinesAreDescribedByTheirValueNotAnEmptyRange() {
        assertEquals(1.0, RecordDetails.flatValue(1.0 to 1.0)!!, 0.0)
        assertEquals(0.0, RecordDetails.flatValue(0.0 to 0.0)!!, 0.0)
        assertEquals("1013", RecordDetails.axisNumber(RecordDetails.flatValue(1013.25 to 1013.25001)!!))
        assertNull(RecordDetails.flatValue(28.0 to 30.1))
    }

    @Test fun optionLabelsDropTheExplanationInBrackets() {
        fun labels(vararg names: String) = RecordDetails.optionLabels(names.map { RecordColumn("k", it, null) })
        assertEquals(
            listOf("服务状态", "LTE RSRP", "LTE RSSNR", "总电平，20 Hz 以上", "values[3]"),
            labels("服务状态（1 在服务中，0 无服务）", "LTE RSRP", "LTE RSSNR（SINR）", "总电平，20 Hz 以上（近似声压级，不计权）", "values[3]"),
        )
        // 半角括号也算
        assertEquals(listOf("A 计权声级 LAF", "偏移"), labels("A 计权声级 LAF", "偏移 (dB)"))
        // 去掉以后重名、或者什么都不剩：分不清是哪一列，都用完整的
        assertEquals(listOf("加速度（含重力）", "加速度（不含重力）"), labels("加速度（含重力）", "加速度（不含重力）"))
        assertEquals(listOf("（未命名）", "照度"), labels("（未命名）", "照度"))
        assertEquals(emptyList<String>(), labels())
    }

    @Test fun optionLabelsDropTheSensorNameEveryColumnStartsWith() {
        fun labels(vararg names: String) = RecordDetails.optionLabels(names.map { RecordColumn("k", it, null) })
        assertEquals(
            listOf("照度", "系统报告的精度"),
            labels("光线传感器 照度", "光线传感器 系统报告的精度（−1 未接触 / 0 不可信）"),
        )
        assertEquals(
            listOf("X 轴", "Y 轴", "合成值"),
            labels("加速度计 X 轴（设备坐标系）", "加速度计 Y 轴（设备坐标系）", "加速度计 合成值（前三个分量）"),
        )
        // 公共部分不在空格处结束：不切断词
        assertEquals(listOf("GPS 观测量条数", "GLONASS 观测量条数"), labels("GPS 观测量条数", "GLONASS 观测量条数"))
        // 只有一列：不动
        assertEquals(listOf("气压计 气压"), labels("气压计 气压"))
        assertEquals(listOf("b", "a"), labels("a b", "a"))
        // 有一列的名字正好是公共的那个词：它留全名，其余的去掉这个词
        assertEquals(listOf("相对湿度", "系统报告的精度"), labels("相对湿度", "相对湿度 系统报告的精度（−1 未接触）"))
        assertEquals(listOf("相对湿度", "相对湿度计 精度"), labels("相对湿度", "相对湿度计 精度"))
    }

    @Test fun axisNumbersUseThreeSignificantDigitsAndARealMinus() {
        assertEquals("0", RecordDetails.axisNumber(0.0))
        assertEquals("0", RecordDetails.axisNumber(-0.0))
        assertEquals("74.9", RecordDetails.axisNumber(74.94))
        assertEquals("1013", RecordDetails.axisNumber(1013.2))
        assertEquals("−2.50", RecordDetails.axisNumber(-2.5))
        assertEquals("0.0210", RecordDetails.axisNumber(0.021))
        assertEquals("−121", RecordDetails.axisNumber(-120.6))
        assertEquals("450", RecordDetails.axisNumber(450.0))
        assertEquals("99.9", RecordDetails.axisNumber(99.94))
        assertEquals("100", RecordDetails.axisNumber(99.96))
        // 特别大、特别小的用指数写法，不写三十几位数字
        assertEquals("−1.00e30", RecordDetails.axisNumber(-1.00000002e30))
        assertEquals("1.50e7", RecordDetails.axisNumber(1.5e7))
        assertEquals("9999999", RecordDetails.axisNumber(9_999_999.0))
        assertEquals("5.96e−8", RecordDetails.axisNumber(5.96046e-8))
        assertEquals("1.00e−5", RecordDetails.axisNumber(9.999e-6))
        assertEquals("0.000100", RecordDetails.axisNumber(1e-4))
    }
}
