package dev.toolbox.core.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 设置页里能改的全部选项。默认值就是第一次安装时的样子。
 *
 * @property showUnsupported 本机缺硬件的工具显示不显示。默认不显示：分类页、首页的工具数、搜索结果里都没有它们。
 * @property hiddenTools 用户自己关掉的工具，和缺硬件的一样，哪里都不列出来。[ALWAYS_SHOWN] 里的关不掉。
 * @property homeTiles 首页三格各显示哪种读数，存的是 `LiveTile` 的枚举名；空的表示没改过。认不出的名称由首页忽略。
 * @property rememberOptions 工具记住上次用的单位、模式这类选项（见 [ToolOptions]）。关掉时已经记下的一并忘掉。
 * @property haptics 触感反馈。振动频谱、节拍器这类工具自己的马达不归它管。
 * @property highContrast 高对比度配色。
 * @property reducedMotion 减少动画。关着的时候仍然跟随系统：系统里关了动画，这里也不动。
 */
data class AppPreferences(
    val showUnsupported: Boolean = false,
    val hiddenTools: Set<ToolId> = emptySet(),
    val homeTiles: List<String> = emptyList(),
    val rememberOptions: Boolean = true,
    val haptics: Boolean = true,
    val highContrast: Boolean = false,
    val reducedMotion: Boolean = false,
) {
    /** 这个工具现在列不列出来。 */
    fun shows(tool: Tool, hardware: HardwareInventory): Boolean =
        tool.id !in hiddenTools && (showUnsupported || hardware.supports(tool))

    /** 打开或关掉一个工具；[ALWAYS_SHOWN] 里的不变。 */
    fun withTool(id: ToolId, shown: Boolean): AppPreferences = when {
        shown -> copy(hiddenTools = hiddenTools - id)
        id in ALWAYS_SHOWN -> this
        else -> copy(hiddenTools = hiddenTools + id)
    }

    companion object {
        /** 关不掉的工具：硬件体检说明为什么有的工具看不见。 */
        val ALWAYS_SHOWN = setOf(ToolId.HARDWARE_CHECK)
    }
}

/**
 * 整个应用的设置：首次启动的体检做过没有，加上设置页里的选项。
 * 接口，方便预览和单元测试换成 [MemoryAppSettings]。
 */
interface AppSettings {
    /** 首次启动的体检看完了没有。看完以后启动直接进首页。 */
    val onboarded: Boolean

    fun markOnboarded()

    val preferences: StateFlow<AppPreferences>

    /** 改选项，在主线程上调。 */
    fun update(change: (AppPreferences) -> AppPreferences)
}

/**
 * 存在 SharedPreferences 里。构造时就全部读出来：启动的第一帧要靠 [onboarded] 决定先画哪一页、按哪套配色画，
 * 文件只有几个很小的值，读一次在毫秒级。
 */
class PreferencesAppSettings(context: Context) : AppSettings {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var onboarded: Boolean = prefs.getBoolean(KEY_ONBOARDED, false)
        private set

    private val state = MutableStateFlow(read(prefs))
    override val preferences: StateFlow<AppPreferences> = state.asStateFlow()

    // apply()：内存里立刻生效，写盘在后台
    override fun markOnboarded() {
        if (onboarded) return
        onboarded = true
        prefs.edit { putBoolean(KEY_ONBOARDED, true) }
    }

    override fun update(change: (AppPreferences) -> AppPreferences) {
        val next = change(state.value)
        if (next == state.value) return
        state.value = next
        prefs.edit {
            putBoolean(KEY_SHOW_UNSUPPORTED, next.showUnsupported)
            putStringSet(KEY_HIDDEN_TOOLS, next.hiddenTools.mapTo(HashSet()) { it.name })
            putString(KEY_HOME_TILES, next.homeTiles.joinToString(SEPARATOR))
            putBoolean(KEY_REMEMBER_OPTIONS, next.rememberOptions)
            putBoolean(KEY_HAPTICS, next.haptics)
            putBoolean(KEY_HIGH_CONTRAST, next.highContrast)
            putBoolean(KEY_REDUCED_MOTION, next.reducedMotion)
        }
    }

    companion object {
        private const val PREFS_NAME = "app_settings"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_SHOW_UNSUPPORTED = "show_unsupported"
        private const val KEY_HIDDEN_TOOLS = "hidden_tools"
        private const val KEY_HOME_TILES = "home_tiles"
        private const val KEY_REMEMBER_OPTIONS = "remember_options"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_HIGH_CONTRAST = "high_contrast"
        private const val KEY_REDUCED_MOTION = "reduced_motion"
        private const val SEPARATOR = ","

        /** 让系统开始在后台读设置文件，马上返回。真正要用时多半已经读好了。 */
        fun preload(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        private fun read(prefs: SharedPreferences): AppPreferences {
            val default = AppPreferences()
            // 以后改名或拆掉的工具认不出来，丢掉就是
            val hidden = prefs.getStringSet(KEY_HIDDEN_TOOLS, null).orEmpty()
            return AppPreferences(
                showUnsupported = prefs.getBoolean(KEY_SHOW_UNSUPPORTED, default.showUnsupported),
                hiddenTools = ToolId.entries.filterTo(mutableSetOf()) { it.name in hidden && it !in AppPreferences.ALWAYS_SHOWN },
                homeTiles = prefs.getString(KEY_HOME_TILES, null).orEmpty().split(SEPARATOR).filter { it.isNotEmpty() },
                rememberOptions = prefs.getBoolean(KEY_REMEMBER_OPTIONS, default.rememberOptions),
                haptics = prefs.getBoolean(KEY_HAPTICS, default.haptics),
                highContrast = prefs.getBoolean(KEY_HIGH_CONTRAST, default.highContrast),
                reducedMotion = prefs.getBoolean(KEY_REDUCED_MOTION, default.reducedMotion),
            )
        }
    }
}

/** 只放在内存里：预览和单元测试用。 */
class MemoryAppSettings(
    onboarded: Boolean = true,
    preferences: AppPreferences = AppPreferences(),
) : AppSettings {
    override var onboarded: Boolean = onboarded
        private set

    private val state = MutableStateFlow(preferences)
    override val preferences: StateFlow<AppPreferences> = state.asStateFlow()

    override fun markOnboarded() {
        onboarded = true
    }

    override fun update(change: (AppPreferences) -> AppPreferences) {
        state.value = change(state.value)
    }
}
