package dev.toolbox.feature.sensorlist

import dev.toolbox.R
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorListCsvTest {

    private val device = SensorListCsv.Device("Google", "sdk_gphone64_x86_64", "14", 34)

    /** 取字符串资源的替身：几样用到的给真名，其余写成「#编号」。 */
    private val text: (Int) -> String = { id ->
        when (id) {
            R.string.source_accelerometer -> "加速度计"
            R.string.unit_m_s2 -> "m/s²"
            R.string.sensor_kind_hardware -> "硬件"
            R.string.sensor_kind_vendor -> "厂商私有"
            R.string.reporting_continuous -> "连续"
            R.string.reporting_on_change -> "变化时"
            R.string.sensorlist_detail_wakeup_both -> "两个版本都有"
            R.string.sensorlist_detail_wakeup_no -> "非唤醒型"
            R.string.sensorlist_csv_yes -> "是"
            R.string.sensorlist_csv_no -> "否"
            else -> "#$id"
        }
    }

    private fun raw(
        type: Int,
        name: String,
        vendor: String,
        wake: Boolean = false,
        default: Boolean = false,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        minDelay: Int = 5_000,
        range: Float = 78.4532f,
        resolution: Float = 0.0023956299f,
        power: Float = 0.17f,
        stringType: String = "android.sensor.t$type",
    ) = RawSensor(
        type, stringType, name, vendor, wake, mode, default,
        SensorHardwareInfo(name, vendor, 3, range, resolution, power, minDelay, mode, wake, 16_667, type, stringType),
    )

    private val raws = listOf(
        raw(1, "BMI Accelerometer", "Bosch", default = true),
        raw(1, "BMI Accelerometer Wakeup", "Bosch", wake = true),
        // 厂商私有，名称里有逗号、引号、换行
        raw(
            65_601, "amd, \"lite\"\nv2", "", mode = ReportingMode.ON_CHANGE, minDelay = 0, range = 1f, resolution = 1f,
            power = 0f, stringType = "qti.sensor.amd",
        ),
    )
    private val entries = SensorListing.build(raws)

    private fun lines(csv: String): List<String> {
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.endsWith("\r\n"))
        return csv.removePrefix("\uFEFF").removeSuffix("\r\n").split("\r\n")
    }

    @Test fun headerFirstThenOneRowPerSensorInListOrderWithCrlf() {
        // 页面上排过序、分过组的也按清单原来的顺序导出
        val items = entries.mapIndexed { i, e -> SensorListItem(e, null, i) }.reversed()
        val csv = SensorListCsv.build(items, device, text)
        // 换行全是 CRLF，没有单独的 LF（名称里的换行在引号里，也是原样的 \n，只出现一次）
        assertEquals(1, Regex("(?<!\r)\n").findAll(csv).count())
        val header = csv.removePrefix("\uFEFF").substringBefore("\r\n")
        assertEquals(SensorListCsv.HEADER.joinToString(","), header)
        assertTrue(header.startsWith("名称,厂商,类型"))
        // 表头 + 两个传感器（唤醒版合并了）；名称里的换行是引号里的 LF，不算一行
        assertEquals(1 + 2, lines(csv).size)
        assertTrue(lines(csv)[1].startsWith("BMI Accelerometer,Bosch,加速度计,1,"))
    }

    @Test fun knownSensorRowHasEveryDetailField() {
        val accel = entries.first { it.type == 1 }
        val extras = SensorExtras(maxDelayMicros = 200_000, fifoReserved = 300, fifoMax = 10_000, dynamic = false, additionalInfo = false)
        val row = SensorListCsv.row(SensorListItem(accel, extras, 0), device, text)
        assertEquals(SensorListCsv.HEADER.size, row.size)
        val byHeader = SensorListCsv.HEADER.zip(row).toMap()
        assertEquals("BMI Accelerometer", byHeader["名称"])
        assertEquals("Bosch", byHeader["厂商"])
        assertEquals("加速度计", byHeader["类型"])
        assertEquals("1", byHeader["类型编号"])
        assertEquals("android.sensor.t1", byHeader["字符串类型"])
        assertEquals("硬件", byHeader["来历"])
        assertEquals("3", byHeader["版本"])
        assertEquals("78.4532", byHeader["量程"])
        assertEquals("0.0023956299", byHeader["分辨率"]) // 不用指数写法
        assertEquals("m/s²", byHeader["单位"])
        assertEquals("0.17", byHeader["功耗 (mA)"])
        assertEquals("5000", byHeader["最快采样间隔 (µs)"])
        assertEquals("200000", byHeader["最慢采样间隔 (µs)"])
        assertEquals("200", byHeader["标称最高采样率 (Hz)"])
        assertEquals("300", byHeader["FIFO 预留 (条)"])
        assertEquals("10000", byHeader["FIFO 最多 (条)"])
        assertEquals("两个版本都有", byHeader["唤醒"])
        assertEquals("连续", byHeader["上报方式"])
        assertEquals("否", byHeader["外接"])
        assertEquals("Google sdk_gphone64_x86_64", byHeader["设备"])
        assertEquals("Android 14（API 34）", byHeader["系统版本"])
    }

    @Test fun unknownValuesAreBlankNotZero() {
        val vendor = entries.first { it.type == 65_601 }
        val row = SensorListCsv.HEADER.zip(SensorListCsv.row(SensorListItem(vendor, null, 0), device, text)).toMap()
        assertEquals("", row["类型"]) // 厂商私有：没有中文类型名
        assertEquals("", row["单位"])
        assertEquals("厂商私有", row["来历"])
        assertEquals("0", row["功耗 (mA)"]) // 厂商填的就是 0，照写
        assertEquals("", row["最快采样间隔 (µs)"]) // 变化时上报：没有固定间隔
        assertEquals("", row["最慢采样间隔 (µs)"]) // 额外参数没读到
        assertEquals("", row["标称最高采样率 (Hz)"])
        assertEquals("", row["FIFO 预留 (条)"])
        assertEquals("", row["外接"])
        assertEquals("变化时", row["上报方式"])
    }

    @Test fun commasQuotesAndNewlinesAreEscaped() {
        assertEquals("plain", SensorListCsv.escape("plain"))
        assertEquals("\"a,b\"", SensorListCsv.escape("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", SensorListCsv.escape("say \"hi\""))
        assertEquals("\"two\r\nlines\"", SensorListCsv.escape("two\r\nlines"))
        assertEquals("\"x\ny\"", SensorListCsv.escape("x\ny"))

        val csv = SensorListCsv.build(entries.mapIndexed { i, e -> SensorListItem(e, null, i) }, device, text)
        assertTrue(csv.contains("\r\n\"amd, \"\"lite\"\"\nv2\",,"))
    }

    @Test fun numbersArePlainAndNonFiniteIsBlank() {
        assertEquals("0", SensorListCsv.number(0f))
        assertEquals("0", SensorListCsv.number(-0f))
        assertEquals("1000000000", SensorListCsv.number(1e9f))
        assertEquals("0.0000000596", SensorListCsv.number(5.96e-8f))
        assertEquals("19.6133", SensorListCsv.number(19.6133f))
        assertEquals("", SensorListCsv.number(Float.NaN))
        assertEquals("", SensorListCsv.number(Float.POSITIVE_INFINITY))
    }

    @Test fun deviceNameDoesNotRepeatTheBrand() {
        assertEquals("Google Pixel 7", SensorListCsv.Device("Google", "Pixel 7", "14", 34).name)
        assertEquals("Xiaomi 2201123C", SensorListCsv.Device("Xiaomi", "2201123C", "13", 33).name)
        assertEquals("samsung SM-S9180", SensorListCsv.Device("samsung", "SM-S9180", "14", 34).name)
        assertEquals("OnePlus PJD110", SensorListCsv.Device("OnePlus", "OnePlus PJD110", "14", 34).name)
        assertFalse(SensorListCsv.Device("Google", "Pixel 7", "14", 34).system.contains(","))
    }
}
