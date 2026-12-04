package dev.toolbox.feature.ruler

import android.content.Context
import androidx.core.content.edit

/**
 * 直尺校准的存储：每块屏幕、每个分辨率档位（[RulerDisplay.key]）一个「每毫米多少像素」。
 * 折叠屏的内外屏、手机切换分辨率后像素密度都不一样，各自校准。
 */
interface RulerCalibrationStore {
    /** 读出全部校准；可能读磁盘，不要在主线程上调。 */
    fun load(): Map<String, Float>

    /** 存一块屏幕的校准；null 表示删掉（恢复系统值）。 */
    fun save(displayKey: String, pxPerMm: Float?)
}

/** 存在本机的 SharedPreferences 里，清除 app 数据时一起清掉。 */
class PreferencesRulerCalibrationStore(context: Context) : RulerCalibrationStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): Map<String, Float> = buildMap {
        prefs.all.forEach { (key, value) ->
            if (key.startsWith(KEY_PREFIX) && value is Float) put(key.removePrefix(KEY_PREFIX), value)
        }
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(displayKey: String, pxPerMm: Float?) = prefs.edit {
        if (pxPerMm == null) remove(KEY_PREFIX + displayKey) else putFloat(KEY_PREFIX + displayKey, pxPerMm)
    }

    private companion object {
        const val PREFS_NAME = "ruler_calibration"
        const val KEY_PREFIX = "px_per_mm."
    }
}
