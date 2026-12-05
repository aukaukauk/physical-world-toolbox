package dev.toolbox.feature.nfc

import android.nfc.FormatException
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.inspectChip
import dev.toolbox.core.nfc.summarize
import dev.toolbox.core.nfc.transit.TransitCardReader
import dev.toolbox.core.nfc.transit.TransitResult
import dev.toolbox.core.nfc.transit.asApduTransport
import dev.toolbox.core.nfc.writeNdef
import java.io.IOException

/**
 * 一张贴上来的卡能做的事。全部是阻塞调用，在 IO 线程上调。
 * 单元测试里用假的实现代替系统的 [Tag]。
 */
interface NfcTagHandle {
    val hasIsoDep: Boolean
    fun summarize(): NfcTagSummary
    fun write(records: List<NdefRecordData>): NdefWriteResult

    /** 写完后重新读一次 NDEF 消息；读不到（标签移开、刚格式化的标签）时为 null。 */
    fun readBack(): List<NdefRecordData>?

    /** 连接 IsoDep 读交通联合钱包；连不上时返回 null。 */
    fun readTransit(): TransitResult?

    /** 摘要之后的芯片体检（签名、内存、计数器、FeliCa 系统码）；不适用或没做成时为 null。 */
    fun inspectChip(summary: NfcTagSummary): ChipInspection? = null
}

/** 系统 [Tag] 的实现。 */
internal class AndroidTagHandle(private val tag: Tag) : NfcTagHandle {
    override val hasIsoDep: Boolean get() = IsoDep::class.java.name in tag.techList

    override fun summarize(): NfcTagSummary = tag.summarize()

    override fun inspectChip(summary: NfcTagSummary): ChipInspection? = tag.inspectChip(summary)

    override fun write(records: List<NdefRecordData>): NdefWriteResult = writeNdef(tag, records)

    override fun readBack(): List<NdefRecordData>? = try {
        Ndef.get(tag)?.let { ndef ->
            ndef.connect()
            ndef.use { connected ->
                connected.ndefMessage?.records?.map { NdefRecordData(it.tnf.toInt(), it.type, it.id, it.payload) }.orEmpty()
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: FormatException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    override fun readTransit(): TransitResult? {
        val iso = IsoDep.get(tag) ?: return null
        return try {
            iso.connect()
            iso.timeout = TRANSIT_TIMEOUT_MILLIS
            TransitCardReader.read(iso.asApduTransport())
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalStateException) {
            null
        } finally {
            try {
                iso.close()
            } catch (_: IOException) {
                // 卡已经移开，没有要关的连接
            }
        }
    }

    private companion object {
        /** 部分交通卡的钱包命令要几百毫秒，系统默认的超时偏短。 */
        const val TRANSIT_TIMEOUT_MILLIS = 3000
    }
}
