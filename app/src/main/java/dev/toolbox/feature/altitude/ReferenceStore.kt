package dev.toolbox.feature.altitude

import android.content.Context
import androidx.core.content.edit

/** 记住上次的校准：离开页面、关掉 app 之后再打开接着用。 */
interface ReferenceStore {
    /** 没有校准过时为 null。会读磁盘，不要在主线程上调。 */
    fun load(): Reference?

    /** 标准大气等于没有校准，存它就是清掉。 */
    fun save(reference: Reference)
}

/** 存在本工具自己的 SharedPreferences 里。只存气压、海拔数值和时间，不存经纬度。 */
class PreferencesReferenceStore(context: Context) : ReferenceStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): Reference? {
        val kind = prefs.getString(KEY_KIND, null)?.let { name -> ReferenceKind.entries.firstOrNull { it.name == name } } ?: return null
        val qnh = prefs.getString(KEY_QNH, null)?.toDoubleOrNull()?.takeIf(BaroMath::isPlausibleQnh) ?: return null
        val setAt = prefs.getLong(KEY_SET_AT, 0L).takeIf { it > 0 } ?: return null
        return Reference(
            qnhHpa = qnh,
            kind = kind,
            altitudeMeters = prefs.getString(KEY_ALTITUDE, null)?.toDoubleOrNull(),
            accuracyMeters = prefs.getString(KEY_ACCURACY, null)?.toFloatOrNull(),
            setAtMillis = setAt,
        )
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(reference: Reference) = prefs.edit {
        clear()
        val setAt = reference.setAtMillis
        if (reference.kind == ReferenceKind.STANDARD || setAt == null) return@edit
        putString(KEY_KIND, reference.kind.name)
        putString(KEY_QNH, reference.qnhHpa.toString())
        putLong(KEY_SET_AT, setAt)
        reference.altitudeMeters?.let { putString(KEY_ALTITUDE, it.toString()) }
        reference.accuracyMeters?.let { putString(KEY_ACCURACY, it.toString()) }
    }

    private companion object {
        const val PREFS_NAME = "altitude"
        const val KEY_KIND = "reference_kind"
        const val KEY_QNH = "reference_hpa"
        const val KEY_ALTITUDE = "reference_altitude"
        const val KEY_ACCURACY = "reference_accuracy"
        const val KEY_SET_AT = "reference_set_at"
    }
}
