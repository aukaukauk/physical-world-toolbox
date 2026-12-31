package dev.toolbox.core.nfc

import android.app.Activity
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
import android.os.Handler
import android.os.Looper
import dev.toolbox.core.tr
import dev.toolbox.ui.theme.PageTransitionCount
import java.io.IOException

enum class NfcAvailability { UNSUPPORTED, DISABLED, READY }

/**
 * 每个前台读卡页面持有一个实例，在主线程随页面进入和离开调用 [start]、[stop]。
 *
 * 关读卡模式要等系统的 NFC 服务答复，主线程会停几十毫秒，正好卡在收起页面的动画上。所以 [stop] 只是马上不再理会读到的卡，
 * 真正关掉等页面都不动了再做；这之前又有页面要读卡，就直接换成它的回调，不先关再开。
 */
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

    /** 前台独占标签分发，每次发现标签都在系统读卡回调线程通知调用方。再次调用会替换回调。 */
    fun start(onTag: (Tag) -> Unit) {
        val nfc = adapter ?: return
        closing?.let(handler::removeCallbacks)
        closing = null
        val mine = Any()
        round = mine
        nfc.enableReaderMode(activity, { tag -> if (round === mine) onTag(tag) }, TECH_ALL, null)
        started = true
    }

    fun stop() {
        if (!started) return
        started = false
        round = null
        val nfc = adapter ?: return
        closing?.let(handler::removeCallbacks)
        closing = object : Runnable {
            private var waited = 0L

            override fun run() {
                if (PageTransitionCount.running > 0 && waited < CLOSE_WAIT_MILLIS) {
                    waited += CLOSE_CHECK_MILLIS
                    handler.postDelayed(this, CLOSE_CHECK_MILLIS)
                    return
                }
                closing = null
                // 等的时候应用退到后台、页面销毁了：读卡模式跟着界面一起停，不用再关
                if (!activity.isDestroyed) nfc.disableReaderMode(activity)
            }
        }.also { handler.postDelayed(it, CLOSE_CHECK_MILLIS) }
    }

    private companion object {
        val handler by lazy { Handler(Looper.getMainLooper()) }

        /** 排着的关闭。读卡模式整个界面只有一份，所以各页共用。只在主线程上用。 */
        var closing: Runnable? = null

        /** 现在哪一轮读到的卡算数，读卡线程也会看。 */
        @Volatile
        var round: Any? = null

        const val CLOSE_CHECK_MILLIS = 100L
        const val CLOSE_WAIT_MILLIS = 1_500L

        /** 四种标签技术都轮询。保留系统的 NDEF 探测，让回调中的标签可以通过 Ndef.get 读写。 */
        const val TECH_ALL = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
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
        NdefWriteResult.Failed(tr("写入未完成，标签已移开", "Write incomplete. The tag was moved away"))
    } catch (_: UnsupportedOperationException) {
        NdefWriteResult.Failed(tr("本机不支持此标签的 NFC 技术", "This phone does not support the tag’s NFC technology"))
    } catch (_: SecurityException) {
        NdefWriteResult.Failed(tr("系统拒绝访问标签，请重新贴卡", "The system refused access to the tag. Hold it again"))
    } catch (_: FormatException) {
        NdefWriteResult.Failed(tr("无法识别要写入的内容格式", "The format of the content to write is not recognized"))
    } catch (_: NdefFormatException) {
        NdefWriteResult.Failed(tr("要写入的内容格式错误", "The content to write is malformed"))
    } catch (_: IOException) {
        NdefWriteResult.Failed(tr("写入失败，请重新读取标签确认内容", "Write failed. Read the tag again to check its content"))
    }
}
