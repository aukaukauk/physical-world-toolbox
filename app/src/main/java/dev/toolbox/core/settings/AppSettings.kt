package dev.toolbox.core.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 整个应用的少量设置：首次启动的体检做过没有、缺硬件的工具显示不显示。
 * 接口，方便预览和单元测试换成 [MemoryAppSettings]。
 */
interface AppSettings {
    /** 首次启动的体检看完了没有。看完以后启动直接进首页。 */
    val onboarded: Boolean

    fun markOnboarded()

    /** 本机缺硬件的工具显示不显示。默认不显示：分类页、首页的工具数、搜索结果里都没有它们。 */
    val showUnsupported: StateFlow<Boolean>

    fun setShowUnsupported(show: Boolean)
}

/**
 * 存在 SharedPreferences 里。构造时就把两个值读出来：启动的第一帧要靠 [onboarded] 决定先画哪一页，
 * 文件只有两个布尔值，读一次在毫秒级。
 */
class PreferencesAppSettings(context: Context) : AppSettings {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var onboarded: Boolean = prefs.getBoolean(KEY_ONBOARDED, false)
        private set

    private val show = MutableStateFlow(prefs.getBoolean(KEY_SHOW_UNSUPPORTED, false))
    override val showUnsupported: StateFlow<Boolean> = show.asStateFlow()

    // apply()：内存里立刻生效，写盘在后台
    override fun markOnboarded() {
        if (onboarded) return
        onboarded = true
        prefs.edit { putBoolean(KEY_ONBOARDED, true) }
    }

    override fun setShowUnsupported(show: Boolean) {
        if (this.show.value == show) return
        this.show.value = show
        prefs.edit { putBoolean(KEY_SHOW_UNSUPPORTED, show) }
    }

    private companion object {
        const val PREFS_NAME = "app_settings"
        const val KEY_ONBOARDED = "onboarded"
        const val KEY_SHOW_UNSUPPORTED = "show_unsupported"
    }
}

/** 只放在内存里：预览和单元测试用。 */
class MemoryAppSettings(onboarded: Boolean = true, showUnsupported: Boolean = false) : AppSettings {
    override var onboarded: Boolean = onboarded
        private set

    private val show = MutableStateFlow(showUnsupported)
    override val showUnsupported: StateFlow<Boolean> = show.asStateFlow()

    override fun markOnboarded() {
        onboarded = true
    }

    override fun setShowUnsupported(show: Boolean) {
        this.show.value = show
    }
}
