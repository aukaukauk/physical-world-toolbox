package dev.toolbox.core.nfc.transit

import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.NfcB
import java.io.IOException

/** 系统 [Tag] 在交通卡这一侧的样子。这一层只转发，不做判断；通信异常原样抛给探测器。 */
class AndroidTransitTag(private val tag: Tag) : TransitTag {
    override val techs: Set<TransitTech>
        get() {
            val list = tag.techList
            if (IsoDep::class.java.name !in list) return emptySet()
            return setOf(if (NfcB::class.java.name in list) TransitTech.ISO_DEP_B else TransitTech.ISO_DEP_A)
        }

    override fun openApdu(): ApduLink? {
        val iso = IsoDep.get(tag) ?: return null
        return if (connect(iso)) IsoDepLink(iso) else null
    }
}

private class IsoDepLink(private val iso: IsoDep) : ApduLink {
    /** 关掉连接时系统把超时恢复成默认值，重连后要再设一次。 */
    private var timeout: Int? = null

    override fun transceive(command: ByteArray): ByteArray = iso.transceive(command)

    override fun setTimeout(millis: Int) {
        timeout = millis
        iso.timeout = millis
    }

    override fun reconnect(): Boolean {
        close()
        if (!connect(iso)) return false
        timeout?.let { iso.timeout = it }
        return true
    }

    override fun close() {
        try {
            iso.close()
        } catch (_: IOException) {
            // 卡已经移开，没有要关的连接
        } catch (_: SecurityException) {
            // 标签已经失效
        }
    }
}

/** 连上；卡已经移开、系统收回了标签时返回 false。 */
private fun connect(iso: IsoDep): Boolean = try {
    iso.connect()
    true
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
} catch (_: IllegalStateException) {
    false
}
