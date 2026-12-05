package dev.toolbox.core.nfc

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.NfcManager
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.provider.Settings
import java.io.IOException

enum class NfcAvailability { UNSUPPORTED, DISABLED, READY }

/** 每个前台读卡页面持有一个实例，在主线程随页面进入和离开调用 [start]、[stop]。 */
class NfcReader(private val activity: Activity) {
    private val adapter = if (activity.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)) {
        activity.getSystemService(NfcManager::class.java)?.defaultAdapter
    } else {
        null
    }
    private var started = false

    fun availability(): NfcAvailability = when {
        adapter == null -> NfcAvailability.UNSUPPORTED
        adapter.isEnabled -> NfcAvailability.READY
        else -> NfcAvailability.DISABLED
    }

    fun settingsIntent(): Intent = Intent(Settings.ACTION_NFC_SETTINGS)

    /**
     * 前台独占标签分发，每次发现标签都在系统读卡回调线程通知调用方。再次调用会替换回调。
     *
     * @param techs 要轮询的技术（[TECH_ALL]、[TECH_ISO_DEP]）。
     * @param skipNdefCheck 为真时不让系统先做 NDEF 探测：只和 CPU 卡对话的页面用，省掉贴卡后的那几次来回；
     *   这时回调里的标签不能用 Ndef.get 读写。
     */
    fun start(techs: Int = TECH_ALL, skipNdefCheck: Boolean = false, onTag: (Tag) -> Unit) {
        val nfc = adapter ?: return
        val flags = if (skipNdefCheck) techs or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK else techs
        nfc.enableReaderMode(activity, onTag, flags, null)
        started = true
    }

    fun stop() {
        if (started) {
            adapter?.disableReaderMode(activity)
            started = false
        }
    }

    companion object {
        /** 四种标签技术都轮询（NFC 页）。默认保留系统的 NDEF 探测，让回调中的标签可以通过 Ndef.get 读写。 */
        const val TECH_ALL = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V

        /** 只轮询 ISO 14443 A / B：银行卡、证件这类 CPU 卡都在这两种里。 */
        const val TECH_ISO_DEP = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B
    }
}

sealed interface NdefWriteResult {
    data object Written : NdefWriteResult
    data object ReadOnly : NdefWriteResult
    data class TooLarge(val needed: Int, val capacity: Int) : NdefWriteResult
    data object NotNdef : NdefWriteResult
    data class Failed(val reason: String) : NdefWriteResult
}

internal fun checkNdefWrite(needed: Int, capacity: Int, writable: Boolean): NdefWriteResult? = when {
    !writable -> NdefWriteResult.ReadOnly
    needed > capacity -> NdefWriteResult.TooLarge(needed, capacity)
    else -> null
}

private fun List<NdefRecordData>.asAndroidMessage(): NdefMessage {
    validateNdefRecords(this)
    return NdefMessage(map { NdefRecord(it.tnf.toShort(), it.type, it.id, it.payload) }.toTypedArray())
}

/**
 * 在 IO 线程写入一条完整消息。已格式化的标签先核对可写性和实际编码长度。
 * 只支持格式化的标签没有公开的容量或可写性查询，由系统在格式化并写入时检查。
 */
fun writeNdef(tag: Tag, records: List<NdefRecordData>): NdefWriteResult {
    return try {
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            val message = records.asAndroidMessage()
            checkNdefWrite(message.byteArrayLength, ndef.maxSize, ndef.isWritable)?.let { return it }
            ndef.connect()
            ndef.use { it.writeNdefMessage(message) }
        } else {
            val formatable = NdefFormatable.get(tag) ?: return NdefWriteResult.NotNdef
            val message = records.asAndroidMessage()
            formatable.connect()
            formatable.use { it.format(message) }
        }
        NdefWriteResult.Written
    } catch (_: TagLostException) {
        NdefWriteResult.Failed("写入未完成，标签已移开")
    } catch (_: UnsupportedOperationException) {
        NdefWriteResult.Failed("当前设备无法使用标签报告的 NFC 技术")
    } catch (_: SecurityException) {
        NdefWriteResult.Failed("系统拒绝访问标签，请重新贴卡")
    } catch (_: FormatException) {
        NdefWriteResult.Failed("系统无法识别要写入的 NDEF 格式")
    } catch (_: NdefFormatException) {
        NdefWriteResult.Failed("要写入的 NDEF 记录格式有误")
    } catch (_: IOException) {
        NdefWriteResult.Failed("标签通信或写入失败，请重新贴卡读取并确认内容")
    }
}
