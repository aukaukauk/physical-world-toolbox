package dev.toolbox.feature.category

import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryModelTest {

    private val everything = HardwareInventory.EVERYTHING

    private fun state(
        category: Category,
        hardware: HardwareInventory = everything,
        showUnsupported: Boolean = true,
    ) = buildCategoryUiState(category, ToolCatalog, hardware, AppPreferences(showUnsupported = showUnsupported))

    private fun cards(category: Category, hardware: HardwareInventory = everything) =
        state(category, hardware).sections.flatMap { it.cards }.associateBy { it.tool.id }

    // ── 缺硬件的工具默认不显示 ──

    @Test
    fun `tools and sources without their hardware are left out unless shown`() {
        val noMic = HardwareInventory(everything.present - Hardware.MICROPHONE)
        val hidden = state(Category.SOUND, noMic, showUnsupported = false)
        val cards = hidden.sections.flatMap { it.cards }
        assertTrue(cards.none { it.status == ToolCardStatus.UNSUPPORTED })
        assertFalse(ToolId.SOUND_LEVEL in cards.map { it.tool.id })
        // 头部的数只数显示出来的
        assertEquals(cards.size, hidden.header.total)
        assertEquals(hidden.sections.map { it.cards.size }, hidden.header.parts.map { it.count })
        assertTrue(hidden.sources.none { it.status == SourcePillStatus.ABSENT })

        val shown = state(Category.SOUND, noMic, showUnsupported = true)
        assertEquals(9, shown.header.total)
        assertEquals(ToolCardStatus.UNSUPPORTED, shown.sections.flatMap { it.cards }.first { it.tool.id == ToolId.SOUND_LEVEL }.status)
    }

    @Test
    fun `a section whose tools are all hidden goes away`() {
        // 测距一栏只有 Wi-Fi RTT，要一种少见的硬件
        val plain = HardwareInventory(everything.present - Hardware.WIFI_RTT)
        val all = state(Category.WIRELESS, plain, showUnsupported = true)
        val hidden = state(Category.WIRELESS, plain, showUnsupported = false)
        assertEquals(all.sections.size - 1, hidden.sections.size)
        assertTrue(hidden.sections.all { it.cards.isNotEmpty() })
        assertEquals(all.header.total - 1, hidden.header.total)
    }

    @Test
    fun `tools the user turned off are left out even when unsupported ones show`() {
        val off = AppPreferences(showUnsupported = true, hiddenTools = setOf(ToolId.LEVEL, ToolId.PEDOMETER))
        val all = state(Category.MOTION)
        val some = buildCategoryUiState(Category.MOTION, ToolCatalog, everything, off)
        assertEquals(
            all.sections.flatMap { it.cards }.map { it.tool.id } - setOf(ToolId.LEVEL, ToolId.PEDOMETER),
            some.sections.flatMap { it.cards }.map { it.tool.id },
        )
    }

    @Test
    fun `nothing is hidden on a phone that has everything`() {
        Category.entries.forEach { c ->
            assertEquals("$c", state(c, showUnsupported = true), state(c, showUnsupported = false))
        }
    }

    // ── 分栏和头部 ──

    @Test
    fun `sections follow the catalog and every tool appears once`() {
        Category.entries.forEach { c ->
            val s = state(c)
            assertEquals(ToolCatalog.sections(c).map { it.title }, s.sections.map { it.title })
            assertEquals(ToolCatalog.sections(c).map { it.note }, s.sections.map { it.note })
            assertEquals(
                ToolCatalog.inCategory(c).map { it.id }.sorted(),
                s.sections.flatMap { it.cards }.map { it.tool.id }.sorted(),
            )
        }
        assertEquals(listOf(10, 9, 7, 7, 8, 4, 5), Category.entries.map { c -> state(c).sections.sumOf { it.cards.size } })
    }

    @Test
    fun `sound sections carry the prototype notes`() {
        val (measure, emit) = state(Category.SOUND).sections
        assertEquals(R.string.section_measure, measure.title)
        assertEquals(R.string.section_note_sound_measure, measure.note)
        assertEquals(R.string.section_emit, emit.title)
        assertEquals(R.string.section_note_no_permission, emit.note)
        // 「导航」一栏有的要权限有的不要，不标；「卫星」一栏都要定位权限
        assertEquals(
            listOf(null, R.string.section_note_location),
            state(Category.POSITION).sections.map { it.note },
        )
    }

    @Test
    fun `header counts come from the catalog`() {
        val light = state(Category.LIGHT_COLOR).header
        assertEquals(10, light.total)
        assertEquals(listOf(4, 6), light.parts.map { it.count })
        assertEquals(listOf(5, 4), state(Category.SOUND).header.parts.map { it.count })
        for (c in listOf(Category.MOTION, Category.POSITION, Category.WIRELESS, Category.OTHER, Category.DEVICE)) {
            assertTrue(state(c).header.parts.isEmpty())
        }
    }

    @Test
    fun `header text is built from the string function`() {
        // 用假的取字符串函数代替资源：只检查拼接顺序和参数
        val text = state(Category.LIGHT_COLOR).header.format { id, args ->
            when (id) {
                R.string.catalog_tool_count -> "${args[0]} 个工具"
                R.string.catalog_section_count -> "${args[0]} 个${args[1]}"
                R.string.catalog_count_separator -> " · "
                R.string.catalog_section_separator -> "，"
                R.string.section_measure -> "测量"
                R.string.section_emit -> "发出"
                else -> error("unexpected string $id")
            }
        }
        assertEquals("10 个工具 · 4 个测量，6 个发出", text)
    }

    // ── 工具卡 ──

    @Test
    fun `card status follows implementation and hardware`() {
        val sound = cards(Category.SOUND)
        assertEquals(ToolCardStatus.READY, sound.getValue(ToolId.SOUND_LEVEL).status)
        assertTrue(sound.getValue(ToolId.SOUND_LEVEL).clickable)
        // 硬件齐全时：做完的工具可以点，没做完的显示「待做」、不可点。跟着目录走，不写死哪个工具没做完
        Category.entries.flatMap { cards(it).values }.forEach { card ->
            val expected = if (card.tool.implemented) ToolCardStatus.READY else ToolCardStatus.TODO
            assertEquals(card.tool.id.name, expected, card.status)
            assertEquals(card.tool.id.name, card.tool.implemented, card.clickable)
        }

        val withoutMic = cards(Category.SOUND, HardwareInventory(everything.present - Hardware.MICROPHONE))
        // 本机不支持优先于待做，已实现的工具也不可点
        assertEquals(ToolCardStatus.UNSUPPORTED, withoutMic.getValue(ToolId.SOUND_LEVEL).status)
        assertEquals(ToolCardStatus.UNSUPPORTED, withoutMic.getValue(ToolId.PITCH).status)
        assertEquals(ToolCardStatus.READY, withoutMic.getValue(ToolId.SOUND_GENERATOR).status)
        assertFalse(withoutMic.getValue(ToolId.SOUND_LEVEL).clickable)
    }

    @Test
    fun `the first light tools open, the camera ones need a back camera`() {
        val firstLight = setOf(
            ToolId.LIGHT_METER, ToolId.COLOR_PICKER, ToolId.COLOR_TEMPERATURE,
            ToolId.FLASH, ToolId.COLOR_GENERATOR,
        )
        assertTrue(
            cards(Category.LIGHT_COLOR).filterKeys { it in firstLight }.values.all { it.status == ToolCardStatus.READY },
        )
        val noCamera = cards(Category.LIGHT_COLOR, HardwareInventory(everything.present - Hardware.BACK_CAMERA))
        assertEquals(
            setOf(ToolId.COLOR_PICKER, ToolId.COLOR_TEMPERATURE),
            noCamera.values.filter { it.status == ToolCardStatus.UNSUPPORTED }.map { it.tool.id }.toSet(),
        )
    }

    @Test
    fun `the compass needs a magnetometer even when a rotation vector is there`() {
        val noMag = HardwareInventory(everything.present - Hardware.MAGNETOMETER)
        assertEquals(ToolCardStatus.UNSUPPORTED, cards(Category.POSITION, noMag).getValue(ToolId.COMPASS).status)
    }

    // ── 背后的数据源 ──

    @Test
    fun `source pills follow the catalog order`() {
        Category.entries.forEach { c ->
            assertEquals(ToolCatalog.sourcesBehind(c), state(c).sources.map { it.source })
        }
    }

    @Test
    fun `pending and absent sources are grey and not clickable`() {
        val position = state(Category.POSITION).sources.associate { it.source to it.status }
        assertEquals(SourcePillStatus.AVAILABLE, position[DataSourceId.MAGNETIC_FIELD])
        assertEquals(SourcePillStatus.AVAILABLE, position[DataSourceId.PRESSURE])
        assertEquals(SourcePillStatus.AVAILABLE, position[DataSourceId.GNSS_MEASUREMENTS])
        val wirelessAll = state(Category.WIRELESS).sources.associate { it.source to it.status }
        assertEquals(SourcePillStatus.AVAILABLE, wirelessAll[DataSourceId.BLUETOOTH])

        val noBarometer = HardwareInventory(everything.present - Hardware.BAROMETER)
        val pressure = state(Category.POSITION, noBarometer).sources.single { it.source == DataSourceId.PRESSURE }
        assertEquals(SourcePillStatus.ABSENT, pressure.status)
        assertFalse(pressure.clickable)

        // 本机没有优先于待做
        val noWifi = HardwareInventory(everything.present - Hardware.WIFI)
        val wireless = state(Category.WIRELESS, noWifi).sources.associate { it.source to it.status }
        assertEquals(SourcePillStatus.ABSENT, wireless[DataSourceId.WIFI])
        assertEquals(SourcePillStatus.AVAILABLE, wireless[DataSourceId.CELLULAR])

        // 只有本机有、这一轮接了的可点
        Category.entries.forEach { c ->
            state(c).sources.forEach { pill ->
                assertEquals(!pill.source.pending, pill.clickable)
            }
        }
    }
}
