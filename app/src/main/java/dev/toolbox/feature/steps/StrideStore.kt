package dev.toolbox.feature.steps

import android.content.Context
import androidx.core.content.edit

/** 记住用户设的步长（厘米）。 */
interface StrideStore {
    /** 没设过时为 null。会读磁盘，不要在主线程上调。 */
    fun load(): Int?

    fun save(strideCm: Int)
}

/** 存在本工具自己的 SharedPreferences 里。 */
class PreferencesStrideStore(context: Context) : StrideStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): Int? = if (prefs.contains(KEY_STRIDE)) prefs.getInt(KEY_STRIDE, StepTracker.DEFAULT_STRIDE_CM) else null

    // apply()：内存里立刻生效，写盘在后台
    override fun save(strideCm: Int) = prefs.edit { putInt(KEY_STRIDE, strideCm) }

    private companion object {
        const val PREFS_NAME = "pedometer"
        const val KEY_STRIDE = "stride_cm"
    }
}
