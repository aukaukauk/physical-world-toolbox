package dev.toolbox.feature.strobe

import android.content.Context
import androidx.core.content.edit

/** 记住用户在开始前的确认卡上勾了「不再提醒」。 */
interface StrobeConfirmStore {
    /** 会读磁盘，不要在主线程上调。 */
    fun skipConfirm(): Boolean

    fun setSkipConfirm(skip: Boolean)
}

/** 存在本工具自己的 SharedPreferences 里。 */
class PreferencesStrobeConfirmStore(context: Context) : StrobeConfirmStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件，两个方法都在后台线程上调
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun skipConfirm(): Boolean = prefs.getBoolean(KEY_SKIP_CONFIRM, false)

    override fun setSkipConfirm(skip: Boolean) = prefs.edit { putBoolean(KEY_SKIP_CONFIRM, skip) }

    private companion object {
        const val PREFS_NAME = "strobe"
        const val KEY_SKIP_CONFIRM = "skip_confirm"
    }
}
