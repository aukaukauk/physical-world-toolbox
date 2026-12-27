package dev.toolbox.feature.hid

import android.content.Context
import androidx.core.content.edit

/** 触摸板的两个选择：对方是哪种系统、灵敏度。 */
data class TouchpadSettings(val system: HostSystem = HostSystem.WINDOWS, val speed: PointerSpeed = PointerSpeed.MEDIUM)

/** 记住触摸板的选择。 */
interface TouchpadStore {
    /** 会读磁盘，不要在主线程上调。 */
    fun load(): TouchpadSettings

    fun save(settings: TouchpadSettings)
}

/** 存在本工具自己的 SharedPreferences 里。 */
class PreferencesTouchpadStore(context: Context) : TouchpadStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): TouchpadSettings {
        val default = TouchpadSettings()
        return TouchpadSettings(
            system = HostSystem.entries.firstOrNull { it.name == prefs.getString(KEY_SYSTEM, null) } ?: default.system,
            speed = PointerSpeed.entries.firstOrNull { it.name == prefs.getString(KEY_SPEED, null) } ?: default.speed,
        )
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(settings: TouchpadSettings) = prefs.edit {
        putString(KEY_SYSTEM, settings.system.name)
        putString(KEY_SPEED, settings.speed.name)
    }

    private companion object {
        const val PREFS_NAME = "hid_touchpad"
        const val KEY_SYSTEM = "system"
        const val KEY_SPEED = "speed"
    }
}
