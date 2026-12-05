package dev.toolbox.core.nfc.transit

import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.NfcB
import android.nfc.tech.NfcF
import android.nfc.tech.TagTechnology
import java.io.IOException

/** 系统 [Tag] 在交通卡这一侧的样子。这一层只转发，不做判断；通信异常原样抛给探测器。 */
class AndroidTransitTag(private val tag: Tag) : TransitTag {
    override val techs: Set<TransitTech>
        get() {
            val list = tag.techList
            return buildSet {
                if (IsoDep::class.java.name in list) {
                    add(if (NfcB::class.java.name in list) TransitTech.ISO_DEP_B else TransitTech.ISO_DEP_A)
                }
                if (NfcF::class.java.name in list) add(TransitTech.FELICA)
            }
        }

    override fun openApdu(): ApduLink? {
        val iso = IsoDep.get(tag) ?: return null
        return if (connect(iso)) IsoDepLink(iso) else null
    }

    override fun openFelica(): FelicaLink? {
        // 后面每一帧都要带 IDm；不是 8 字节的标签没法对话
        val idm = tag.id?.takeIf { it.size == FELICA_IDM_SIZE } ?: return null
        val nfcF = NfcF.get(tag) ?: return null
        val systemCode = nfcF.systemCode?.takeIf { it.size == 2 }?.let { ((it[0].toInt() and 0xff) shl 8) or (it[1].toInt() and 0xff) }
        return if (connect(nfcF)) NfcFLink(nfcF, idm, systemCode) else null
    }
}

/** 一条系统连接：重连、关闭的写法两种技术一样，只有超时各设各的。 */
private abstract class TechLink(private val tech: TagTechnology) : CardLink {
    /** 关掉连接时系统把超时恢复成默认值，重连后要再设一次。 */
    private var timeout: Int? = null

    protected abstract fun applyTimeout(millis: Int)

    override fun setTimeout(millis: Int) {
        timeout = millis
        applyTimeout(millis)
    }

    override fun reconnect(): Boolean {
        close()
        if (!connect(tech)) return false
        timeout?.let(::applyTimeout)
        return true
    }

    override fun close() {
        try {
            tech.close()
        } catch (_: IOException) {
            // 卡已经移开，没有要关的连接
        } catch (_: SecurityException) {
            // 标签已经失效
        }
    }
}

private class IsoDepLink(private val iso: IsoDep) : TechLink(iso), ApduLink {
    override fun transceive(command: ByteArray): ByteArray = iso.transceive(command)

    override fun applyTimeout(millis: Int) {
        iso.timeout = millis
    }
}

private class NfcFLink(private val nfcF: NfcF, idm: ByteArray, override val systemCode: Int?) : TechLink(nfcF), FelicaLink {
    private val discoveredIdm = idm.copyOf()

    override val idm: ByteArray get() = discoveredIdm.copyOf()

    override fun transceive(frame: ByteArray): ByteArray = nfcF.transceive(frame)

    override fun applyTimeout(millis: Int) {
        nfcF.timeout = millis
    }
}

/** 连上；卡已经移开、系统收回了标签时返回 false。 */
private fun connect(tech: TagTechnology): Boolean = try {
    tech.connect()
    true
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
} catch (_: IllegalStateException) {
    false
}
