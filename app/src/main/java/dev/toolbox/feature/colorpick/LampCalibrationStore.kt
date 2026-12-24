package dev.toolbox.feature.colorpick

import android.content.Context
import androidx.core.content.edit

/** 记住贴屏取色的校准。读取会读磁盘，不要在主线程上调。 */
internal interface LampCalibrationStore {
    fun load(): LampCalibration?

    fun save(calibration: LampCalibration)
}

internal class PreferencesLampCalibrationStore(context: Context) : LampCalibrationStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：读取在后台线程上
    private val prefs by lazy { appContext.getSharedPreferences("screen_color", Context.MODE_PRIVATE) }

    override fun load() = LampCalibration.decode(prefs.getString(KEY_CALIBRATION, null))

    override fun save(calibration: LampCalibration) = prefs.edit { putString(KEY_CALIBRATION, calibration.encode()) }

    private companion object {
        const val KEY_CALIBRATION = "calibration"
    }
}
