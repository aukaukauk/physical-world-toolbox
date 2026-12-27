package dev.toolbox.core.nfc

import android.nfc.Tag
import android.nfc.tech.MifareUltralight
import android.nfc.tech.NfcA
import android.nfc.tech.NfcF
import java.io.IOException

/**
 * 在摘要之后对芯片做的检查（原厂签名、按页内存、计数器；FeliCa 的系统码）。请在 IO 线程调用。
 * 不是 NFC-A 的 Type 2 标签、也不是 FeliCa 时返回 null。标签中途移开时返回已经拿到的部分。
 */
internal fun Tag.inspectChip(summary: NfcTagSummary): ChipInspection? {
    val techs = summary.techs
    return when {
        "NfcA" in techs && ("MifareUltralight" in techs || summary.ultralight != null) -> {
            val nfcA = NfcA.get(this) ?: return null
            val link = NfcALink(nfcA)
            if (!link.open()) return null
            try {
                inspectType2(
                    version = summary.ultralight?.versionHex?.let(::hexBytes),
                    ultralightType = MifareUltralight.get(this)?.type,
                    uid = id ?: ByteArray(0),
                    link = link,
                )
            } finally {
                link.close()
            }
        }
        "NfcF" in techs -> NfcF.get(this)?.let(::inspectFelica)
        else -> null
    }
}

/** 连上 NTAG21x / Ultralight EV1 设密码或取消密码；连不上、不是 NFC-A 时算没做成。请在 IO 线程调用。 */
internal fun Tag.withType2Link(block: (ChipLink) -> PasswordResult): PasswordResult {
    val link = NfcALink(NfcA.get(this) ?: return PasswordResult.UNSUPPORTED)
    if (!link.open()) return PasswordResult.FAILED
    return try {
        block(link)
    } finally {
        link.close()
    }
}

/** 系统码、PMm 是轮询时拿到的，不用连接；再发「请求系统码」拿全部系统码，不回答（FeliCa Lite）就只用轮询的那一个。 */
private fun inspectFelica(nfcF: NfcF): ChipInspection {
    val polled = nfcF.systemCode?.takeIf { it.size == 2 }?.let { ((it[0].toInt() and 0xff) shl 8) or (it[1].toInt() and 0xff) }
    val idm = nfcF.tag.id
    val listed = if (idm != null && idm.size == 8) {
        val command = byteArrayOf(REQUEST_SYSTEM_CODE_LENGTH, REQUEST_SYSTEM_CODE) + idm
        try {
            nfcF.connect()
            parseSystemCodes(nfcF.transceive(command))
        } catch (_: IOException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalStateException) {
            emptyList()
        } finally {
            closeQuietly { nfcF.close() }
        }
    } else {
        emptyList()
    }
    val codes = listed.ifEmpty { listOfNotNull(polled) }
    return ChipInspection(
        chip = null,
        signature = null,
        counters = null,
        counterDisabled = false,
        protection = null,
        dump = null,
        felica = FelicaInfo(codes, nfcF.manufacturer?.takeIf { it.isNotEmpty() }),
    )
}

/** [ChipLink] 的系统实现：一条 NfcA 连接，通信错误和系统在标签失效时抛的异常都当成这条命令失败。 */
private class NfcALink(private val nfcA: NfcA) : ChipLink {
    fun open(): Boolean = attempt { nfcA.connect() } != null

    fun close() = closeQuietly { nfcA.close() }

    override fun exchange(command: ByteArray): ByteArray? = attempt { nfcA.transceive(command) }

    override fun reconnect(): Boolean {
        close()
        return open()
    }

    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

private inline fun closeQuietly(close: () -> Unit) {
    try {
        close()
    } catch (_: IOException) {
        // 标签已经移开，没有要关的连接
    } catch (_: SecurityException) {
        // 同上：标签对象已经失效
    }
}

private fun hexBytes(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    return ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toIntOrNull(16)?.toByte() ?: return null }
}

private const val REQUEST_SYSTEM_CODE_LENGTH: Byte = 0x0A
private const val REQUEST_SYSTEM_CODE: Byte = 0x0C
