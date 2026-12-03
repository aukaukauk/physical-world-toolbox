package dev.toolbox.feature.category

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Direction
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.HardwareInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CategoryModelTest {

    private val everything = HardwareInventory.EVERYTHING

    private fun state(category: Category, hardware: HardwareInventory = everything) =
        buildCategoryUiState(category, ToolCatalog, hardware)

    @Test
    fun `tool counts match the catalog`() {
        val counts = Category.entries.map { state(it).toolCount }
        assertEquals(listOf(9, 10, 4, 8, 7, 6, 3), counts)
        // 每张卡都出现一次
        Category.entries.forEach { c -> assertEquals(state(c).toolCount, state(c).groups.sumOf { it.cards.size }) }
    }

    @Test
    fun `only the three emit categories have two groups and split counts`() {
        assertEquals(6 to 3, state(Category.LIGHT_COLOR).directionCounts)
        assertEquals(7 to 3, state(Category.SOUND).directionCounts)
        // NFC 测发都有，放在测量栏
        assertEquals(5 to 1, state(Category.WIRELESS).directionCounts)
        for (c in listOf(Category.MOTION, Category.SIZE_ANGLE, Category.POSITION, Category.DEVICE)) {
            assertNull(state(c).directionCounts)
            assertEquals(listOf(Direction.MEASURE), state(c).groups.map { it.direction })
        }
        assertEquals(listOf(Direction.MEASURE, Direction.EMIT), state(Category.SOUND).groups.map { it.direction })
    }

    @Test
    fun `sound groups carry the prototype permission notes`() {
        val (measure, emit) = state(Category.SOUND).groups
        assertEquals(GroupPermissionNote.Requires(listOf(AppPermission.MICROPHONE)), measure.permissionNote)
        assertEquals(GroupPermissionNote.None, emit.permissionNote)
    }

    @Test
    fun `mixed or optional permissions give no note`() {
        // 运动：计步要身体活动，其余不要
        assertNull(state(Category.MOTION).groups.single().permissionNote)
        // 位置：指南针只有可选权限
        assertNull(state(Category.POSITION).groups.single().permissionNote)
        assertNull(groupPermissionNote(emptyList()))
        assertNull(groupPermissionNote(listOf(ToolCatalog[ToolId.COMPASS])))
        assertEquals(GroupPermissionNote.None, groupPermissionNote(listOf(ToolCatalog[ToolId.LEVEL])))
    }

    @Test
    fun `card status follows implementation and hardware`() {
        val cards = state(Category.SOUND).groups.flatMap { it.cards }.associateBy { it.tool.id }
        assertEquals(ToolCardStatus.READY, cards.getValue(ToolId.SOUND_LEVEL).status)
        assertEquals(ToolCardStatus.TODO, cards.getValue(ToolId.PITCH).status)

        val noMic = HardwareInventory(everything.present - Hardware.MICROPHONE)
        val withoutMic = state(Category.SOUND, noMic).groups.flatMap { it.cards }.associateBy { it.tool.id }
        // 本机不支持优先于待做，已实现的工具也不可点
        assertEquals(ToolCardStatus.UNSUPPORTED, withoutMic.getValue(ToolId.SOUND_LEVEL).status)
        assertEquals(ToolCardStatus.UNSUPPORTED, withoutMic.getValue(ToolId.PITCH).status)
        assertEquals(ToolCardStatus.TODO, withoutMic.getValue(ToolId.TONE_GENERATOR).status)
        assertEquals(false, withoutMic.getValue(ToolId.SOUND_LEVEL).clickable)
        assertEquals(true, cards.getValue(ToolId.SOUND_LEVEL).clickable)
    }
}
