package dev.toolbox.feature.settings

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.home.HomeTiles
import dev.toolbox.feature.home.LiveTile

/**
 * 设置页第一页要的东西。
 *
 * @property shownTools 现在列出来的工具个数，[totalTools] 是一共几个。
 */
data class SettingsUiState(
    val preferences: AppPreferences,
    val homeTiles: List<LiveTile>,
    val shownTools: Int,
    val totalTools: Int,
) {
    companion object {
        fun of(
            preferences: AppPreferences,
            catalog: ToolCatalog,
            hardware: HardwareInventory,
            availableTiles: List<LiveTile>,
        ) = SettingsUiState(
            preferences = preferences,
            homeTiles = HomeTiles.resolve(preferences.homeTiles, availableTiles),
            shownTools = catalog.all.count { preferences.shows(it, hardware) },
            totalTools = catalog.all.size,
        )
    }
}

/** 「显示的工具」里的一行。 */
data class ToolSwitchUi(val tool: Tool, val shown: Boolean)

/** 「显示的工具」里的一组，就是一个分类。 */
data class ToolGroupUi(val category: Category, val tools: List<ToolSwitchUi>)

/**
 * @property unsupported 本机缺硬件的工具有几个；一个都不缺时不出那个开关。
 */
data class VisibleToolsUiState(
    val showUnsupported: Boolean,
    val unsupported: Int,
    val groups: List<ToolGroupUi>,
) {
    /** 从头数 [rows] 个工具，后面的先不要。 */
    fun firstGroups(rows: Int): List<ToolGroupUi> {
        var left = rows
        return groups.mapNotNull { group ->
            val tools = group.tools.take(left)
            left -= tools.size
            if (tools.isEmpty()) null else group.copy(tools = tools)
        }
    }

    companion object {
        /**
         * 顺序和分类页一致。缺硬件的工具没打开时不列在下面：开着的开关对不上看不见的工具，只会让人糊涂。
         * 关不掉的（[AppPreferences.ALWAYS_SHOWN]）也不列。
         */
        fun of(preferences: AppPreferences, catalog: ToolCatalog, hardware: HardwareInventory): VisibleToolsUiState {
            val groups = Category.entries.map { category ->
                val tools = catalog.sections(category).flatMap { it.tools }.map { catalog[it] }
                    .filter { it.id !in AppPreferences.ALWAYS_SHOWN }
                    .filter { preferences.showUnsupported || hardware.supports(it) }
                ToolGroupUi(category, tools.map { ToolSwitchUi(it, it.id !in preferences.hiddenTools) })
            }
            return VisibleToolsUiState(
                showUnsupported = preferences.showUnsupported,
                unsupported = catalog.all.count { !hardware.supports(it) },
                groups = groups.filter { it.tools.isNotEmpty() },
            )
        }
    }
}

/** 许可正文的排版。 */
object LicenseLayout {
    /**
     * 原文按 80 列硬换行，在手机上会一长一短地断。这里按空行分段，段内接成一行，由屏幕自己换行；
     * 只有横线的行是纯文本里的分隔线，去掉。
     */
    fun paragraphs(text: String): List<String> = text.replace("\r\n", "\n")
        .lines()
        .map { it.trim() }
        .map { line -> if (line.length >= 3 && line.all { it == '-' || it == '=' }) "" else line }
        .joinToString("\n")
        .split(Regex("\n{2,}"))
        .map { it.replace('\n', ' ').trim() }
        .filter { it.isNotEmpty() }

    /** 从头数到够 [characters] 个字的那一段，后面的先不要；没这么多时是全部。 */
    fun first(paragraphs: List<String>, characters: Int): List<String> {
        var count = 0
        for ((i, text) in paragraphs.withIndex()) {
            count += text.length
            if (count >= characters) return paragraphs.subList(0, i + 1)
        }
        return paragraphs
    }
}
