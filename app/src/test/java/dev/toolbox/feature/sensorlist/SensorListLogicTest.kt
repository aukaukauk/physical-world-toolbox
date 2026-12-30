package dev.toolbox.feature.sensorlist

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorKind
import dev.toolbox.core.source.SensorListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorListLogicTest {

    private fun info(
        name: String,
        vendor: String,
        type: Int,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        minDelay: Int = 5_000,
        power: Float = 0.2f,
        wake: Boolean = false,
    ) = SensorHardwareInfo(name, vendor, 1, 10f, 0.01f, power, minDelay, mode, wake, 16_667, type, "")

    private fun raw(
        type: Int,
        name: String,
        vendor: String,
        wake: Boolean = false,
        default: Boolean = false,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        minDelay: Int = 5_000,
        power: Float = 0.2f,
        stringType: String = "android.sensor.t$type",
    ) = RawSensor(type, stringType, name, vendor, wake, mode, default, info(name, vendor, type, mode, minDelay, power, wake))

    /** 一台假手机：加速度计（唤醒、非唤醒两个版本）、光线（变化时）、陀螺仪、一个融合的旋转向量、两个厂商私有。 */
    private val raws = listOf(
        raw(1, "BMI Accelerometer", "Bosch", default = true, minDelay = 2_500, power = 0.15f),
        raw(1, "BMI Accelerometer Wakeup", "Bosch", wake = true, minDelay = 2_500, power = 0.15f),
        raw(5, "Light", "AMS", default = true, mode = ReportingMode.ON_CHANGE, minDelay = 0, power = 0.1f),
        raw(4, "BMI Gyroscope", "Bosch", default = true, minDelay = 5_000, power = 0.9f),
        raw(11, "Rotation Vector", "AOSP", default = true, minDelay = 10_000, power = 0f),
        raw(65_600, "pickup", "Qualcomm", mode = ReportingMode.ONE_SHOT, minDelay = -1, power = 0f, stringType = "qti.sensor.pickup"),
        raw(65_601, "amd", "", mode = ReportingMode.ON_CHANGE, minDelay = 0, power = 0f, stringType = "qti.sensor.amd"),
    )

    private val entries: List<SensorEntry> = SensorListing.build(raws)
    private val items = entries.mapIndexed { i, e -> SensorListItem(e, null, i) }

    private val noTitle: (SensorEntry) -> String? = { null }
    private val titles: (SensorEntry) -> String? = { e ->
        when (e.type) {
            1 -> "加速度计"
            5 -> "光线"
            4 -> "陀螺仪"
            11 -> "旋转矢量"
            else -> null
        }
    }

    private fun names(list: List<SensorListItem>) = list.map { it.entry.name }

    @Test
    fun `counts go by where a sensor comes from, without the empty ones`() {
        val c = SensorListLogic.counts(entries)
        assertEquals(6, c.total)
        assertEquals(listOf(SensorKind.HARDWARE to 3, SensorKind.COMPOSITE to 1, SensorKind.VENDOR to 2), c.kinds)
    }

    @Test
    fun `each entry maps back to its raw sensor`() {
        val keys = SensorListing.instanceKeys(raws)
        entries.forEach { e ->
            val i = SensorListLogic.rawIndexFor(e, raws, keys)!!
            assertEquals(e.type, raws[i].type)
        }
        // 加速度计是 Builtin 键，对到系统的默认实例（非唤醒的那个）
        val accel = entries.first { it.type == 1 }
        assertEquals(SourceKey.Builtin(DataSourceId.ACCELEROMETER), accel.key)
        assertEquals(0, SensorListLogic.rawIndexFor(accel, raws, keys))
        // 厂商私有按实例键
        val amd = entries.first { it.type == 65_601 }
        assertEquals(6, SensorListLogic.rawIndexFor(amd, raws, keys))
        // 对不上的
        val stray = amd.copy(key = SourceKey.Sensor(9, "nope", "", false))
        assertNull(SensorListLogic.rawIndexFor(stray, raws, keys))
    }

    @Test
    fun `filter matches every word across name, vendor, string type, title and type number`() {
        val noTitleIndex = SensorListLogic.Filter(items, noTitle)
        val translated = SensorListLogic.Filter(items, titles)
        assertEquals(items, noTitleIndex.match("  "))
        assertEquals(listOf("BMI Accelerometer", "BMI Gyroscope"), names(noTitleIndex.match("bosch")))
        assertEquals(listOf("BMI Gyroscope"), names(noTitleIndex.match("BMI gyro")))
        assertEquals(listOf("Light"), names(translated.match("光线")))
        assertEquals(emptyList<String>(), names(noTitleIndex.match("光线")))
        // 清单里厂商私有的按字符串类型排：amd 在 pickup 前面
        assertEquals(listOf("amd", "pickup"), names(noTitleIndex.match("qti.sensor")))
        assertEquals(listOf("amd"), names(noTitleIndex.match("65601")))
        assertEquals(emptyList<String>(), names(noTitleIndex.match("bosch light")))
    }

    @Test
    fun `blank queries avoid the index and translated labels are built just once per list`() {
        var reads = 0
        val f = SensorListLogic.Filter(items) { entry ->
            reads++
            titles(entry)
        }
        assertEquals(items, f.match(" \t"))
        assertEquals(0, reads)
        assertEquals(listOf("Light"), names(f.match("光线")))
        assertEquals(listOf("BMI Gyroscope"), names(f.match(" \tBoSCH\nGYro ")))
        assertEquals(items, f.match(""))
        assertEquals(items.size, reads)
        assertEquals(entries, SensorListing.build(raws, SensorListing.instanceKeys(raws)))
    }

    @Test
    fun `a known sensor shows its title and model, an unknown one its own name and vendor`() {
        val accelerometer = entries.first { it.type == 1 }.copy(name = "BMI Accelerometer Non-wakeup")
        assertEquals("加速度计", SensorListLogic.displayName(accelerometer, "加速度计"))
        assertEquals("BMI Accelerometer", SensorListLogic.subtitle(accelerometer, "加速度计"))
        assertEquals("Bosch", SensorListLogic.subtitle(accelerometer.copy(name = ""), "加速度计"))
        val pickup = entries.first { it.type == 65_600 }
        assertEquals("pickup", SensorListLogic.displayName(pickup, null))
        assertEquals("Qualcomm", SensorListLogic.subtitle(pickup, null))
        assertEquals("qti.sensor.pickup", SensorListLogic.displayName(pickup.copy(name = ""), null))
    }
}
