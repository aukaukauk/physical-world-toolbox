package dev.toolbox.feature.records

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordOriginTest {
    private val zone = ZoneOffset.ofHours(8)
    private val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()

    private val vendorKey = SourceKey.Sensor(65_601, "qti.sensor.amd_lite", "Qualcomm", wakeUp = false)
    private val gameRotationKey = SourceKey.Sensor(15, "Game Rotation Vector", "AOSP", wakeUp = false)
    private val secondAccelKey = SourceKey.Sensor(1, "Second Accelerometer", "Bosch", wakeUp = false, ordinal = 0)

    private fun meta(tool: ToolId?, sourceKey: String?) = RecordMeta(
        id = "r",
        tool = tool,
        sourceKey = sourceKey,
        title = "标题",
        startedAtEpochMillis = now - 60_000,
        endedAtEpochMillis = now - 30_000,
        columns = listOf(RecordColumn("x", "x 轴", "m/s²")),
        rowCount = 100,
        fileBytes = 2_000,
        complete = true,
        stopReason = RecordStopReason.USER,
    )

    @Test fun toolWinsOverSourceKey() {
        // 声级计也记下了它读的麦克风：按工具算
        val origin = RecordOrigins.of(meta(ToolId.SOUND_LEVEL, DataSourceId.MICROPHONE.key.encode()))
        assertEquals(RecordOrigin.Tool(ToolId.SOUND_LEVEL), origin)
        assertEquals(Category.SOUND, RecordOrigins.category(origin))
    }

    @Test fun builtinSourceRecordShowsTheSourceNameIconAndCategory() {
        val item = RecordsModel.item(meta(null, DataSourceId.PRESSURE.key.encode()), now, zone)
        assertEquals(RecordOrigin.Source(SourceKey.Builtin(DataSourceId.PRESSURE)), item.origin)
        assertNull(item.tool)
        assertEquals(Category.POSITION, item.category)
        assertEquals(SourceName.Res(DataSourceId.PRESSURE.title), RecordOrigins.sourceName(SourceKey.Builtin(DataSourceId.PRESSURE)))
        assertEquals(DataSourceId.PRESSURE, RecordOrigins.iconSource(SourceKey.Builtin(DataSourceId.PRESSURE)))

        assertEquals(Category.LIGHT_COLOR, RecordsModel.item(meta(null, "LIGHT"), now, zone).category)
        assertEquals(Category.DEVICE, RecordsModel.item(meta(null, "BATTERY"), now, zone).category)
    }

    @Test fun otherStandardSensorsUseTheirTypeNameAndCategory() {
        val origin = RecordOrigins.of(meta(null, gameRotationKey.encode()))
        assertEquals(RecordOrigin.Source(gameRotationKey), origin)
        val info = SensorTypes[15]!!
        assertEquals(SourceName.Res(info.title), RecordOrigins.sourceName(gameRotationKey))
        assertEquals(info.category, RecordOrigins.category(origin))

        // 同类型的第二个实例借默认实例的图标
        assertEquals(DataSourceId.ACCELEROMETER, RecordOrigins.iconSource(secondAccelKey))
        assertEquals(Category.MOTION, RecordOrigins.category(RecordOrigin.Source(secondAccelKey)))
    }

    @Test fun vendorSensorsShowTheSystemNameNotUnknown() {
        val item = RecordsModel.item(meta(null, vendorKey.encode()), now, zone)
        assertEquals(RecordOrigin.Source(vendorKey), item.origin)
        assertEquals(Category.DEVICE, item.category) // 和全传感器列表一样，用设备本体的颜色
        assertEquals(SourceName.Raw("qti.sensor.amd_lite"), RecordOrigins.sourceName(vendorKey))
        assertNull(RecordOrigins.iconSource(vendorKey)) // 通用的传感器图标

        // 名字是空的：写类型编号
        assertEquals(SourceName.Unnamed(65_700), RecordOrigins.sourceName(SourceKey.Sensor(65_700, "  ", "x", wakeUp = true)))
        // 名字里的中文、空格、斜杠原样还原
        val odd = SourceKey.Sensor(65_702, "压力 / 温度 50%", "厂商", wakeUp = false, ordinal = 2)
        assertEquals(SourceName.Raw("压力 / 温度 50%"), RecordOrigins.sourceName((RecordOrigins.of(meta(null, odd.encode())) as RecordOrigin.Source).key))
    }

    @Test fun toolsRecordedTogetherAreShownAsTools() {
        val together = meta(null, "MICROPHONE@SOUND_LEVEL,PRESSURE")
        val origin = RecordOrigins.of(together) as RecordOrigin.Source
        assertEquals(listOf(ToolId.SOUND_LEVEL, null), origin.tools)
        assertEquals(Category.SOUND, RecordOrigins.category(origin))
        val detail = RecordDetails.of(together, now, zone) { true }
        assertFalse(detail.toolOpenable)
        assertFalse(detail.sourceOpenable)
        // 只有数据源的，和以前一样
        assertTrue((RecordOrigins.of(meta(null, "MICROPHONE,PRESSURE")) as RecordOrigin.Source).tools.isEmpty())
    }

    @Test fun aToolsRecordKnowsWhichSourceItCameFrom() {
        // 光线不变就不报：照度计录的，中间也是没变
        val detail = RecordDetails.of(meta(ToolId.LIGHT_METER, "LIGHT"), now, zone)
        assertEquals(setOf(DataSourceId.LIGHT.key), detail.onChange)
        assertEquals(listOf(ToolId.LIGHT_METER), detail.tools)
    }

    @Test fun unparsableOrMissingSourceKeyStaysUnknownWithoutCrashing() {
        for (bad in listOf(null, "", "NOT_A_SOURCE", "s-1-n-0-zz-00", "s-1-x-0-41-42", "s--1-n-0-41-42", "s-1-n-0-414", "s-1-n")) {
            val item = RecordsModel.item(meta(null, bad), now, zone)
            assertEquals(bad.toString(), RecordOrigin.Unknown, item.origin)
            assertNull(item.category)
            val detail = RecordDetails.of(meta(null, bad), now, zone) { true }
            assertEquals(RecordOrigin.Unknown, detail.origin)
            assertFalse(detail.toolOpenable)
            assertFalse(detail.sourceOpenable)
        }
    }

    @Test fun detailOffersOpeningTheSourceOnlyWhenThisPhoneHasIt() {
        val pressure = meta(null, DataSourceId.PRESSURE.key.encode())
        val yes = RecordDetails.of(pressure, now, zone) { it == SourceKey.Builtin(DataSourceId.PRESSURE) }
        assertTrue(yes.sourceOpenable)
        assertFalse(yes.toolOpenable)
        assertEquals(Category.POSITION, yes.category)
        assertFalse(RecordDetails.of(pressure, now, zone) { false }.sourceOpenable)
        assertFalse(RecordDetails.of(pressure, now, zone).sourceOpenable) // 默认：不知道硬件，不给按钮

        // 工具录的记录不看数据源
        val sound = RecordDetails.of(meta(ToolId.SOUND_LEVEL, DataSourceId.MICROPHONE.key.encode()), now, zone) { true }
        assertTrue(sound.toolOpenable)
        assertFalse(sound.sourceOpenable)
    }

    @Test fun sourceAvailabilityFollowsTheHardwareInventory() {
        val info = SensorHardwareInfo("qti.sensor.amd_lite", "Qualcomm", 1, 1f, 1f, 0f, 0, ReportingMode.ON_CHANGE, false, 16_667, 65_601, "qti.sensor.amd")
        val raw = RawSensor(65_601, "qti.sensor.amd", "qti.sensor.amd_lite", "Qualcomm", false, ReportingMode.ON_CHANGE, false, info)
        val sensors = SensorListing.build(listOf(raw))
        val phone = HardwareInventory(setOf(Hardware.BAROMETER, Hardware.VENDOR_SENSORS), sensors)
        // 清单给这个传感器的键就是录制时编进去的那个
        assertEquals(vendorKey, sensors.single().key)

        assertTrue(RecordOrigins.sourceAvailable(SourceKey.Builtin(DataSourceId.PRESSURE), phone))
        assertFalse(RecordOrigins.sourceAvailable(SourceKey.Builtin(DataSourceId.LIGHT), phone))
        assertTrue(RecordOrigins.sourceAvailable(vendorKey, phone))
        assertFalse(RecordOrigins.sourceAvailable(vendorKey.copy(name = "other"), phone))
        assertFalse(RecordOrigins.sourceAvailable(gameRotationKey, phone))
    }
}
