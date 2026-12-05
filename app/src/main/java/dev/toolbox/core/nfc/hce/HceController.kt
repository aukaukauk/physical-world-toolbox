package dev.toolbox.core.nfc.hce

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.cardemulation.CardEmulation
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import dev.toolbox.core.nfc.NfcAvailability

/** 卡模拟页面在前台时要做的三件事，抽成接口好让页面逻辑在 JVM 上测。 */
interface HcePort {
    /** 让本应用的卡模拟服务在这个界面前台时优先应答。返回系统是否接受。 */
    fun prefer(): Boolean

    /** 撤销 [prefer]。 */
    fun unprefer()

    /** 为真时本机只当卡、不去轮询别的卡（两台安卓互碰时不抢着当读卡器）；为假时恢复系统默认。 */
    fun setListenOnly(on: Boolean)
}

/** 观察模式页面要的端口：在 [HcePort] 之上多一个观察模式开关。 */
interface ObservePort : HcePort {
    /**
     * 打开或关闭观察模式：芯片只听读卡器的轮询、一概不应答。只有当前首选服务所属的应用（或默认钱包）能调，
     * 否则系统返回 false。返回系统是否接受。
     */
    fun setObserveMode(on: Boolean): Boolean

    /**
     * 退出观察模式，三步的顺序不能错：先关观察模式，再恢复轮询，最后撤掉首选。
     * 先撤首选的话，本应用就没资格关观察模式了。停止、暂停、离开页面都走这一个函数。
     */
    fun leaveObserve() {
        setObserveMode(false)
        setListenOnly(false)
        unprefer()
    }
}

/**
 * 卡模拟的前台控制，每个卡模拟页面持有一个实例，在主线程上调用。
 *
 * `CardEmulation` 的调用要求 Activity 处于 resumed，否则抛异常；各厂商系统上还可能抛别的运行时异常。
 * 所以这里的调用全部接住：失败只影响页面上的一句状态，不崩。
 */
class HceController(private val activity: Activity) : ObservePort {
    private val adapter: NfcAdapter? = if (activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)) {
        activity.getSystemService(NfcManager::class.java)?.defaultAdapter
    } else {
        null
    }

    /** 这台手机能不能做主机卡模拟。 */
    val supportsHce: Boolean =
        adapter != null && activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

    // 没有卡模拟特性时不能调 getInstance（会抛 UnsupportedOperationException）
    private val cardEmulation: CardEmulation? = adapter?.takeIf { supportsHce }?.let {
        try {
            CardEmulation.getInstance(it)
        } catch (_: RuntimeException) {
            null
        }
    }

    private val service = ComponentName(activity, TagEmulationService::class.java)
    private var listenOnly = false

    fun availability(): NfcAvailability = when {
        adapter == null -> NfcAvailability.UNSUPPORTED
        adapter.isEnabled -> NfcAvailability.READY
        else -> NfcAvailability.DISABLED
    }

    fun settingsIntent(): Intent = Intent(Settings.ACTION_NFC_SETTINGS)

    override fun prefer(): Boolean = try {
        cardEmulation?.setPreferredService(activity, service) ?: false
    } catch (_: RuntimeException) {
        false
    }

    override fun unprefer() {
        try {
            cardEmulation?.unsetPreferredService(activity)
        } catch (_: RuntimeException) {
            // 页面已经不在前台：系统在界面暂停时自己也会撤销首选
        }
    }

    override fun setListenOnly(on: Boolean) {
        val nfc = adapter ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !supportsHce) return
        if (on == listenOnly) return
        listenOnly = on
        try {
            if (on) listenOnlyApi35(nfc) else resetDiscoveryApi35(nfc)
        } catch (_: RuntimeException) {
            // 不支持改轮询的机器照常模拟，只是两台安卓互碰时可能要多碰一次
        }
    }

    /**
     * 芯片支不支持观察模式。Android 14 及以下、没有卡模拟、NFC 关着时一律 false：
     * NFC 关着时系统的回答不可靠，所以要在 NFC 开着时再问一次。
     */
    fun observeSupported(): Boolean {
        val nfc = adapter ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !supportsHce) return false
        return try {
            nfc.isEnabled && observeSupportedApi35(nfc)
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun setObserveMode(on: Boolean): Boolean {
        val nfc = adapter ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !supportsHce) return false
        return try {
            setObserveModeApi35(nfc, on)
        } catch (_: RuntimeException) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun observeSupportedApi35(nfc: NfcAdapter): Boolean = nfc.isObserveModeSupported

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun setObserveModeApi35(nfc: NfcAdapter, on: Boolean): Boolean = nfc.setObserveModeEnabled(on)

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun listenOnlyApi35(nfc: NfcAdapter) {
        nfc.setDiscoveryTechnology(activity, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP)
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun resetDiscoveryApi35(nfc: NfcAdapter) {
        nfc.resetDiscoveryTechnology(activity)
    }
}
