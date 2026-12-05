package dev.toolbox.feature.beacon

import android.content.Context
import androidx.core.content.edit
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseTxPower

/** 记住上次填的信标内容和档位。 */
interface BeaconStore {
    /** 没存过时为 null。会读磁盘，不要在主线程上调。 */
    fun load(): BeaconDraft?

    fun save(draft: BeaconDraft)
}

/** 存在本工具自己的 SharedPreferences 里，逐项存字符串。 */
class PreferencesBeaconStore(context: Context) : BeaconStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): BeaconDraft? {
        if (!prefs.contains(KEY_UUID)) return null
        val defaults = BeaconDraft()
        fun text(key: String, fallback: String) = prefs.getString(key, null) ?: fallback
        return BeaconDraft(
            format = enumOrNull<BeaconFormat>(prefs.getString(KEY_FORMAT, null)) ?: defaults.format,
            uuid = text(KEY_UUID, defaults.uuid),
            major = text(KEY_MAJOR, defaults.major),
            minor = text(KEY_MINOR, defaults.minor),
            measuredPowerDbm = prefs.getInt(KEY_POWER_1M, defaults.measuredPowerDbm)
                .coerceIn(MEASURED_POWER_MIN, MEASURED_POWER_MAX),
            namespace = text(KEY_NAMESPACE, defaults.namespace),
            instance = text(KEY_INSTANCE, defaults.instance),
            companyId = text(KEY_COMPANY, defaults.companyId),
            payload = text(KEY_PAYLOAD, defaults.payload),
            interval = enumOrNull<AdvertiseInterval>(prefs.getString(KEY_INTERVAL, null)) ?: defaults.interval,
            txPower = enumOrNull<AdvertiseTxPower>(prefs.getString(KEY_TX_POWER, null)) ?: defaults.txPower,
        )
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(draft: BeaconDraft) = prefs.edit {
        putString(KEY_FORMAT, draft.format.name)
        putString(KEY_UUID, draft.uuid)
        putString(KEY_MAJOR, draft.major)
        putString(KEY_MINOR, draft.minor)
        putInt(KEY_POWER_1M, draft.measuredPowerDbm)
        putString(KEY_NAMESPACE, draft.namespace)
        putString(KEY_INSTANCE, draft.instance)
        putString(KEY_COMPANY, draft.companyId)
        putString(KEY_PAYLOAD, draft.payload)
        putString(KEY_INTERVAL, draft.interval.name)
        putString(KEY_TX_POWER, draft.txPower.name)
    }

    private companion object {
        const val PREFS_NAME = "beacon"
        const val KEY_FORMAT = "format"
        const val KEY_UUID = "uuid"
        const val KEY_MAJOR = "major"
        const val KEY_MINOR = "minor"
        const val KEY_POWER_1M = "measured_power_dbm"
        const val KEY_NAMESPACE = "namespace"
        const val KEY_INSTANCE = "instance"
        const val KEY_COMPANY = "company_id"
        const val KEY_PAYLOAD = "payload"
        const val KEY_INTERVAL = "interval"
        const val KEY_TX_POWER = "tx_power"
    }
}

/** 按名字取枚举值；名字不认识（以后改了枚举）时为 null。 */
internal inline fun <reified E : Enum<E>> enumOrNull(name: String?): E? =
    enumValues<E>().firstOrNull { it.name == name }
