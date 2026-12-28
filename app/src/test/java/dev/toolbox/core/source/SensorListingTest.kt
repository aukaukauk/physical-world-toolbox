package dev.toolbox.core.source

import android.hardware.Sensor
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.CctValues
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorPermission
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 系统传感器列表 → 去重后的清单（规则见 [SensorListing]）。 */
class SensorListingTest {

    private fun raw(
        type: Int,
        name: String,
        vendor: String = "V",
        wake: Boolean = false,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        default: Boolean = false,
        stringType: String = "android.sensor.$type",
    ) = RawSensor(
        type, stringType, name, vendor, wake, mode, default,
        SensorHardwareInfo(
            name = name, vendor = vendor, version = 1, maximumRange = 10f, resolution = 0.1f,
            powerMilliAmps = 0.1f, minDelayMicros = 5_000, reportingMode = mode, isWakeUp = wake,
            requestedPeriodMicros = 20_000, type = type, stringType = stringType,
        ),
    )

    @Test
    fun `wake-up and non-wake-up versions merge into one entry`() {
        val list = SensorListing.build(
            listOf(
                raw(Sensor.TYPE_ACCELEROMETER, "lsm6dso Accelerometer Non-wakeup", default = true),
                raw(Sensor.TYPE_ACCELEROMETER, "lsm6dso Accelerometer Wakeup", wake = true),
            ),
        )
        val entry = list.single()
        assertEquals(SourceKey.Builtin(DataSourceId.ACCELEROMETER), entry.key)
        assertTrue(entry.hasWakeUpVariant)
        assertFalse(entry.isWakeUp)
        assertEquals(DataSourceId.ACCELEROMETER, entry.dataSource)
    }

    @Test
    fun `laser distance sensor is found by its exact type name`() {
        fun inventory(vararg raw: RawSensor) = HardwareInventory(emptySet(), SensorListing.build(raw.toList()))
        val found = inventory(raw(70_001, "tof", stringType = "xiaomi.sensor.tof"), raw(70_002, "x", stringType = "xiaomi.sensor.sar"))
        assertEquals("tof", found.tof?.name)
        // 别家的数组排列不知道，不认
        assertNull(inventory(raw(70_001, "tof", stringType = "other.sensor.tof")).tof)
        assertNull(inventory(raw(70_001, "tof", mode = ReportingMode.ONE_SHOT, stringType = "xiaomi.sensor.tof")).tof)
    }

    @Test
    fun `back light sensor is found by its exact type name and prefers the non-wake-up one`() {
        fun inventory(vararg raw: RawSensor) = HardwareInventory(emptySet(), SensorListing.build(raw.toList()))
        val type = "xiaomi.sensor.back_lux"
        val found = inventory(
            raw(Sensor.TYPE_LIGHT, "front", default = true, stringType = "android.sensor.light"),
            raw(70_001, "back Wakeup", wake = true, mode = ReportingMode.ON_CHANGE, stringType = type),
            raw(70_001, "back Non-wakeup", mode = ReportingMode.ON_CHANGE, stringType = type),
            // 同一颗传感器的另一种上报方式，不认
            raw(70_002, "back Strm", stringType = "${type}_strm"),
        )
        assertEquals("back Non-wakeup", found.backLight?.name)
        assertNull(inventory(raw(70_001, "back", stringType = "other.sensor.back_lux")).backLight)
    }

    @Test
    fun `back colour temperature sensor is only the streaming one`() {
        fun inventory(vararg raw: RawSensor) = HardwareInventory(emptySet(), SensorListing.build(raw.toList()))
        val type = "xiaomi.sensor.back_cct_strm"
        val found = inventory(
            // 「变了才报」的那种，两个数的先后各机型不一样，不认
            raw(70_001, "on change", mode = ReportingMode.ON_CHANGE, stringType = "xiaomi.sensor.back_cct"),
            raw(70_002, "front", stringType = "xiaomi.sensor.front_cct_strm"),
            raw(70_003, "back Wakeup", wake = true, stringType = type),
            raw(70_003, "back Non-wakeup", stringType = type),
        )
        assertEquals("back Non-wakeup", found.backCct?.name)
        assertNull(inventory(raw(70_001, "on change", stringType = "xiaomi.sensor.back_cct")).backCct)
        assertNull(inventory(raw(70_001, "back", stringType = "other.sensor.back_cct_strm")).backCct)
    }

    @Test
    fun `representative prefers default, then non-wake-up`() {
        // 只有唤醒型是默认实例的类型（显著运动之类）：代表实例取默认的
        val list = SensorListing.build(
            listOf(
                raw(Sensor.TYPE_SIGNIFICANT_MOTION, "SMD", wake = false, mode = ReportingMode.ONE_SHOT),
                raw(Sensor.TYPE_SIGNIFICANT_MOTION, "SMD Wakeup", wake = true, mode = ReportingMode.ONE_SHOT, default = true),
            ),
        )
        assertTrue(list.single().isWakeUp)
        assertFalse(list.single().subscribable)

        val noDefault = SensorListing.build(
            listOf(
                raw(70000, "foo wake up", wake = true),
                raw(70000, "foo", wake = false),
            ),
        )
        val e = noDefault.single()
        assertFalse(e.isWakeUp)
        assertEquals(SourceKey.Sensor(70000, "foo", "V", wakeUp = false), e.key)
    }

    @Test
    fun `different names of one type are separate entries, only the default gets the builtin key`() {
        val list = SensorListing.build(
            listOf(
                raw(Sensor.TYPE_LIGHT, "Front ALS", mode = ReportingMode.ON_CHANGE, default = true),
                raw(Sensor.TYPE_LIGHT, "Rear ALS", mode = ReportingMode.ON_CHANGE),
            ),
        )
        assertEquals(2, list.size)
        assertEquals(SourceKey.Builtin(DataSourceId.LIGHT), list[0].key)
        assertEquals(SourceKey.Sensor(Sensor.TYPE_LIGHT, "Rear ALS", "V", false), list[1].key)
        // 第二个实例也认得类型：有单位和轴的含义，但不是 DataSourceId
        assertNotNull(list[1].typeInfo)
        assertNull(list[1].dataSource)
    }

    @Test
    fun `identical duplicates stay separate and get ordinals`() {
        val raws = listOf(
            raw(Sensor.TYPE_ACCELEROMETER, "acc", default = true),
            raw(Sensor.TYPE_ACCELEROMETER, "acc"),
            raw(Sensor.TYPE_ACCELEROMETER, "acc", wake = true),
        )
        val keys = SensorListing.instanceKeys(raws)
        assertEquals(listOf(0, 1, 0), keys.map { it.ordinal })
        assertEquals(keys.size, keys.toSet().size)

        val list = SensorListing.build(raws)
        // 第一个非唤醒配第一个唤醒；第二个非唤醒单独一项
        assertEquals(2, list.size)
        assertTrue(list[0].hasWakeUpVariant)
        assertEquals(SourceKey.Builtin(DataSourceId.ACCELEROMETER), list[0].key)
        assertEquals(SourceKey.Sensor(Sensor.TYPE_ACCELEROMETER, "acc", "V", false, ordinal = 1), list[1].key)
    }

    @Test
    fun `vendor sensors are raw only and sorted last`() {
        val list = SensorListing.build(
            listOf(
                raw(65572, "spectral_als", stringType = "xiaomi.sensor.spectral_als", mode = ReportingMode.ON_CHANGE),
                raw(Sensor.TYPE_PRESSURE, "baro", default = true),
                raw(SensorTypes.TYPE_HINGE_ANGLE, "hinge", mode = ReportingMode.ON_CHANGE),
                raw(999, "future type"),
                raw(Sensor.TYPE_ACCELEROMETER, "acc", default = true),
            ),
        )
        assertEquals(listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_PRESSURE, 36, 999, 65572), list.map { it.type })
        val vendor = list.last()
        assertTrue(vendor.isVendorPrivate)
        assertNull(vendor.typeInfo)
        assertEquals(SensorKind.VENDOR, vendor.kind)
        assertEquals("xiaomi.sensor.spectral_als", vendor.stringType)
        assertEquals(SensorKind.UNKNOWN, list[3].kind)
        assertFalse(list[3].isVendorPrivate)
        assertEquals(SensorKind.HARDWARE, list[0].kind)

        val inventory = HardwareInventory(emptySet(), list, rawSensorCount = 5)
        assertEquals(5, inventory.sensorCount)
        assertEquals(1, inventory.vendorSensorCount)
        assertEquals(2, inventory.onChangeSensorCount)
        assertEquals(vendor, inventory.sensorEntry(vendor.key))
        assertEquals(list[0], inventory.sensorEntry(DataSourceId.ACCELEROMETER.key))
        assertNull(inventory.sensorEntry(DataSourceId.MICROPHONE.key))
    }

    @Test
    fun `permission-gated types are listed and say so`() {
        val list = SensorListing.build(
            listOf(
                raw(Sensor.TYPE_STEP_COUNTER, "steps", mode = ReportingMode.ON_CHANGE, default = true),
                raw(Sensor.TYPE_HEART_RATE, "hr", mode = ReportingMode.ON_CHANGE, default = true),
                raw(Sensor.TYPE_GAME_ROTATION_VECTOR, "grv", default = true),
            ),
        )
        assertEquals(SensorPermission.ACTIVITY_RECOGNITION, list[0].requiredPermission)
        assertEquals(SourceKey.Builtin(DataSourceId.STEP_COUNTER), list[0].key)
        assertEquals(SensorPermission.BODY_SENSORS, list.first { it.type == Sensor.TYPE_HEART_RATE }.requiredPermission)
        val grv = list.first { it.type == Sensor.TYPE_GAME_ROTATION_VECTOR }
        assertNull(grv.requiredPermission)
        assertEquals(SensorKind.COMPOSITE, grv.kind)
        // 游戏旋转向量没有 DataSourceId，即使是默认实例也用传感器键
        assertTrue(grv.key is SourceKey.Sensor)
    }

    @Test
    fun `base name strips wake-up markers in common spellings`() {
        assertEquals("BMI260 Accelerometer", SensorListing.baseName("BMI260 Accelerometer Wakeup"))
        assertEquals("BMI260 Accelerometer", SensorListing.baseName("BMI260 Accelerometer Non-wakeup"))
        assertEquals("lsm6dso Gyroscope", SensorListing.baseName("lsm6dso Gyroscope (wake-up)"))
        assertEquals("Light", SensorListing.baseName("Light Wake Up"))
        assertEquals("proximity", SensorListing.baseName("proximity_wakeup"))
        assertEquals("Pressure", SensorListing.baseName("Pressure"))
    }

    @Test
    fun `nominal rate only for continuous sensors`() {
        assertEquals(200f, raw(1, "a").info.nominalRateHz!!, 1e-3f)
        assertNull(raw(5, "b", mode = ReportingMode.ON_CHANGE).info.nominalRateHz)
    }

    @Test
    fun `sensors are asked for 60 Hz, or their own fastest rate if that is slower`() {
        assertEquals(16_667, SENSOR_PERIOD_MICROS)
        assertEquals(MAX_REFRESH_HZ, Math.round(1e6 / SENSOR_PERIOD_MICROS).toInt())
        // 手机上的加速度计（最快 2.5 ms）、模拟器（最快 10 ms）：按 60 Hz
        assertEquals(16_667, effectivePeriodMicros(SENSOR_PERIOD_MICROS, 2_500))
        assertEquals(16_667, effectivePeriodMicros(SENSOR_PERIOD_MICROS, 10_000))
        // 气压计（最快 40 ms）：按自己的最快间隔
        assertEquals(40_000, effectivePeriodMicros(SENSOR_PERIOD_MICROS, 40_000))
        // 「变了才报」：最快间隔是 0，请求的间隔只是上限
        assertEquals(16_667, effectivePeriodMicros(SENSOR_PERIOD_MICROS, 0))
        // 列表页：约 15 Hz，和 SENSOR_DELAY_UI 一样
        assertEquals(66_667, LIST_SENSOR_PERIOD_MICROS)
        assertEquals(
            effectivePeriodMicros(android.hardware.SensorManager.SENSOR_DELAY_UI, 0),
            effectivePeriodMicros(LIST_SENSOR_PERIOD_MICROS, 0),
        )
        // SENSOR_DELAY_* 常量换算成微秒
        assertEquals(20_000, effectivePeriodMicros(android.hardware.SensorManager.SENSOR_DELAY_GAME, 5_000))
        assertEquals(5_000, effectivePeriodMicros(android.hardware.SensorManager.SENSOR_DELAY_FASTEST, 5_000))
    }

    @Test
    fun `every known type has a unique number and vendor base is 65536`() {
        assertEquals(65536, SensorTypes.VENDOR_TYPE_BASE)
        val types = SensorTypes.all.map { it.type }
        assertEquals(types.size, types.toSet().size)
        assertTrue(types.all { it < SensorTypes.VENDOR_TYPE_BASE })
        // 有 DataSourceId 的类型，单位、分类和 DataSourceId 上的一致
        SensorTypes.all.mapNotNull { info -> info.dataSource?.let { info to it } }.forEach { (info, id) ->
            assertEquals("$id", id.unit, info.unit)
            assertEquals("$id", id.category, info.category)
        }
    }

    @Test
    fun `back light and back colour temperature are known by their exact type name`() {
        val sensors = listOf(
            raw(70_001, "lux", mode = ReportingMode.ON_CHANGE, stringType = SensorTypes.BACK_LIGHT),
            raw(70_002, "cct", stringType = SensorTypes.BACK_CCT),
            raw(70_003, "on change", mode = ReportingMode.ON_CHANGE, stringType = "xiaomi.sensor.back_cct"),
            raw(70_004, "other", stringType = "other.sensor.back_lux"),
        )
        val found = HardwareInventory(emptySet(), SensorListing.build(sensors))
        assertEquals(listOf("xiaomi.sensor.back_cct", "other.sensor.back_lux").toSet(), found.vendorSensors.map { it.stringType }.toSet())
        assertEquals(2, found.vendorSensorCount)
        listOf(found.backLight!!, found.backCct!!).forEach {
            // 说得出含义，来历仍然是厂商私有
            assertEquals(Category.LIGHT_COLOR, it.category)
            assertEquals(SensorKind.VENDOR, it.kind)
        }
        // 标准类型不看字符串，厂商类型不看编号
        assertEquals(SensorTypes[Sensor.TYPE_LIGHT], SensorTypes.of(Sensor.TYPE_LIGHT, SensorTypes.BACK_CCT))
        assertNull(SensorTypes.of(70_001, "vendor.sensor.x"))
    }

    @Test
    fun `colour temperature is only read when it was measured`() {
        assertEquals(4870f, CctValues.kelvin(listOf(318f, 4870f, 1f)))
        assertNull(CctValues.kelvin(listOf(7.9f, 4870f)))
        assertNull(CctValues.kelvin(listOf(318f, 662_000f)))
        assertNull(CctValues.kelvin(listOf(318f, 4_294_967_296f)))
        assertNull(CctValues.kelvin(listOf(Float.NaN, 4870f)))
        assertNull(CctValues.kelvin(listOf(318f)))
        assertNull(CctValues.kelvin(emptyList()))
    }
}
