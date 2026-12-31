package dev.toolbox.core.nfc

import android.nfc.FormatException
import android.nfc.Tag
import android.nfc.tech.MifareClassic
import android.nfc.tech.MifareUltralight
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import dev.toolbox.core.tr
import java.io.IOException

/**
 * 列出发现时的标签参数，现场读取当前 NDEF 消息与 Type 2 版本。请在 IO 线程调用。
 * 一次只连接一种技术。标签中途移开时，已取得的参数仍可用于显示。
 */
fun Tag.summarize(): NfcTagSummary {
    val techs = techList.map { it.removePrefix("android.nfc.tech.") }
    val nfcA = NfcA.get(this)
    val sak = nfcA?.sak?.toInt()?.and(0xff)
    val atqa = nfcA?.atqa
    val classic = MifareClassic.get(this)
    val ultralight = MifareUltralight.get(this)
    val ndefInfo = Ndef.get(this)?.readInfo()
    val version = if (nfcA != null && (ultralight != null || mayBeType2(sak, atqa))) {
        tagField {
            nfcA.connect()
            nfcA.use { it.transceive(byteArrayOf(0x60)) }
        }?.takeIf { it.size == 8 }
    } else {
        null
    }
    val model = version?.let(::versionModel) ?: when (ultralight?.type) {
        MifareUltralight.TYPE_ULTRALIGHT_C -> "MIFARE Ultralight C"
        MifareUltralight.TYPE_ULTRALIGHT -> tr("MIFARE Ultralight 系列", "MIFARE Ultralight family")
        MifareUltralight.TYPE_UNKNOWN -> tr("MIFARE Ultralight 兼容卡", "MIFARE Ultralight compatible")
        else -> null
    }
    val classicName = classic?.let {
        val family = when (it.type) {
            MifareClassic.TYPE_CLASSIC -> "MIFARE Classic"
            MifareClassic.TYPE_PLUS -> "MIFARE Plus"
            MifareClassic.TYPE_PRO -> "MIFARE Pro"
            else -> tr("MIFARE Classic 兼容卡", "MIFARE Classic compatible")
        }
        classicLabel(family, it.size)
    }

    return NfcTagSummary(
        uidHex = uidHex(),
        techs = techs,
        typeLabel = classicName ?: model ?: tagFamilyLabel(techs, sak, atqa),
        atqaHex = atqa?.tagHex(),
        sakHex = sak?.let { byteArrayOf(it.toByte()).tagHex() },
        mifareClassic = classic?.let { MifareClassicInfo(it.sectorCount, it.blockCount, it.size) },
        ultralight = model?.let { UltralightInfo(it, version?.tagHex()) },
        ndef = ndefInfo,
    )
}

/** 发现时的 UID（有的卡每次贴上都换一个随机的）。不用连接标签。 */
fun Tag.uidHex(): String = id?.tagHex(":").orEmpty()

private fun Ndef.readInfo(): NdefInfo = NdefInfo(
    type = type,
    maxSize = maxSize,
    isWritable = isWritable,
    canMakeReadOnly = tagField { canMakeReadOnly() },
    message = tagField {
        connect()
        use {
            it.ndefMessage?.records?.map { record ->
                NdefRecordData(record.tnf.toInt(), record.type, record.id, record.payload)
            }.orEmpty()
        }
    },
)

/** 断开、失效标签、消息损坏只影响相应的可选字段。 */
private inline fun <T> tagField(read: () -> T): T? = try {
    read()
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
} catch (_: UnsupportedOperationException) {
    null
} catch (_: FormatException) {
    null
}
