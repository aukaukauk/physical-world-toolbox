package dev.toolbox.feature.category

import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.home.LiveTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryModelTest {

    private val everything = HardwareInventory.EVERYTHING

    private fun state(
        category: Category,
        hardware: HardwareInventory = everything,
        liveTiles: List<LiveTile> = LiveTile.entries,
        showUnsupported: Boolean = true,
    ) = buildCategoryUiState(category, ToolCatalog, hardware, liveTiles, AppPreferences(showUnsupported = showUnsupported))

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
        assertEquals(12, shown.header.total)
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
        val some = buildCategoryUiState(Category.MOTION, ToolCatalog, everything, LiveTile.entries, off)
        assertEquals(
            all.sections.flatMap { it.cards }.map { it.tool.id } - setOf(ToolId.LEVEL, ToolId.PEDOMETER),
            some.sections.flatMap { it.cards }.map { it.tool.id },
        )
        // 实时卡只给照度计、水平仪、指南针：水平仪关掉以后不轮到 G 值仪表
        assertNull(some.liveTile)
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
        assertEquals(listOf(11, 12, 7, 7, 9, 5, 6), Category.entries.map { c -> state(c).sections.sumOf { it.cards.size } })
    }

    @Test
    fun `sound sections carry the prototype notes`() {
        val (measure, emit) = state(Category.SOUND).sections
        assertEquals(R.string.section_measure, measure.title)
        assertEquals(R.string.section_note_sound_measure, measure.note)
        assertEquals(R.string.section_emit, emit.title)
        assertEquals(R.string.section_note_no_permission, emit.note)
        // 位置页前两栏的标题本身就是权限说明，旁边不再有标签；「卫星信号」栏另有标签
        assertEquals(
            listOf(null, null, R.string.section_note_location),
            state(Category.POSITION).sections.map { it.note },
        )
    }

    @Test
    fun `header counts come from the catalog`() {
        val light = state(Category.LIGHT_COLOR).header
        assertEquals(11, light.total)
        assertEquals(listOf(4, 7), light.parts.map { it.count })
        assertEquals(listOf(6, 6), state(Category.SOUND).header.parts.map { it.count })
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
        assertEquals("11 个工具 · 4 个测量，7 个发出", text)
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
        assertEquals(ToolCardStatus.READY, withoutMic.getValue(ToolId.TONE_GENERATOR).status)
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

    // ── 深色实时卡 ──

    @Test
    fun `live card only on the light meter, level and compass`() {
        assertEquals(LiveTile.LIGHT, state(Category.LIGHT_COLOR).liveTile)
        // 水平仪跟着搬到惯性，实时卡也跟过去
        assertEquals(LiveTile.LEVEL, state(Category.MOTION).liveTile)
        assertEquals(LiveTile.COMPASS, state(Category.POSITION).liveTile)
        // 声级计、卫星天空图要权限，不为卡片打开麦克风或定位
        for (c in listOf(Category.SOUND, Category.WIRELESS, Category.OTHER, Category.DEVICE)) {
            assertNull(state(c).liveTile)
        }
        // 每个实时卡对应的工具都在这个分类里
        Category.entries.forEach { c ->
            state(c).liveTile?.let { tile -> assertEquals(c, ToolCatalog[tile.tool!!].category) }
        }
    }

    @Test
    fun `no live card without its reading or when the tool cannot open`() {
        // 本机没有光线传感器：首页不给这一格
        assertNull(state(Category.LIGHT_COLOR, liveTiles = listOf(LiveTile.LEVEL, LiveTile.COMPASS)).liveTile)
        assertNull(state(Category.LIGHT_COLOR, liveTiles = emptyList()).liveTile)
        // 指南针要磁力计：没有磁力计时卡片「本机不支持」，即使有旋转向量也不显示实时值
        val noMag = HardwareInventory(everything.present - Hardware.MAGNETOMETER)
        assertEquals(ToolCardStatus.UNSUPPORTED, cards(Category.POSITION, noMag).getValue(ToolId.COMPASS).status)
        assertNull(state(Category.POSITION, noMag).liveTile)
    }

    @Test
    fun `live text matches the home tiles`() {
        assertEquals("318 lx", CategoryLiveFormat.text(LiveTile.LIGHT, 318.4f, "lx"))
        assertEquals("12.3k lx", CategoryLiveFormat.text(LiveTile.LIGHT, 12_345f, "lx"))
        assertEquals("0.6°", CategoryLiveFormat.text(LiveTile.LEVEL, 0.61f, "lx"))
        assertEquals("247°", CategoryLiveFormat.text(LiveTile.COMPASS, 247.2f, "lx"))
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
