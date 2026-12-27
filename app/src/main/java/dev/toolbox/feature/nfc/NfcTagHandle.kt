package dev.toolbox.feature.nfc

import android.nfc.FormatException
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.PasswordResult
import dev.toolbox.core.nfc.apdu.withIsoDep
import dev.toolbox.core.nfc.clearType2Password
import dev.toolbox.core.nfc.emv.EmvReader
import dev.toolbox.core.nfc.emv.EmvResult
import dev.toolbox.core.nfc.eraseNdef
import dev.toolbox.core.nfc.inspectChip
import dev.toolbox.core.nfc.lockNdef
import dev.toolbox.core.nfc.setType2Password
import dev.toolbox.core.nfc.summarize
import dev.toolbox.core.nfc.transit.AndroidTransitTag
import dev.toolbox.core.nfc.transit.TransitProber
import dev.toolbox.core.nfc.transit.TransitResult
import dev.toolbox.core.nfc.uidHex
import dev.toolbox.core.nfc.withType2Link
import dev.toolbox.core.nfc.writeNdef
import java.io.IOException
import java.security.SecureRandom
import java.time.LocalDate

/**
 * 一张贴上来的卡能做的事。全部是阻塞调用，在 IO 线程上调。
 * 单元测试里用假的实现代替系统的 [Tag]。
 */
interface NfcTagHandle {
    val hasIsoDep: Boolean

    /** 发现时的 UID，写法和 [NfcTagSummary.uidHex] 一样。 */
    val uidHex: String
    fun summarize(): NfcTagSummary
    fun write(records: List<NdefRecordData>): NdefWriteResult

    /** 写完后重新读一次 NDEF 消息；读不到（标签移开、刚格式化的标签）时为 null。 */
    fun readBack(): List<NdefRecordData>?

    /** 探测并读交通卡（射频技术不合适也在结果里说明）；连不上时返回 null。 */
    fun readTransit(): TransitResult?

    /** 摘要之后的芯片体检（签名、内存、计数器、FeliCa 系统码）；不适用或没做成时为 null。 */
    fun inspectChip(summary: NfcTagSummary): ChipInspection? = null

    /** 是不是银行卡。不会让卡里的交易计数增加；连不上、断了时为 null。 */
    fun hasPaymentApp(): Boolean?

    /** 读银行卡对任何读卡器都公开的部分；连不上时为 null。 */
    fun readBank(): EmvResult?

    fun erase(): NdefWriteResult

    /** 永久锁成只读，不能撤销。 */
    fun lock(): NdefWriteResult
    fun setPassword(password: ByteArray): PasswordResult
    fun clearPassword(password: ByteArray): PasswordResult
}

/** 系统 [Tag] 的实现。 */
internal class AndroidTagHandle(private val tag: Tag) : NfcTagHandle {
    override val hasIsoDep: Boolean get() = IsoDep::class.java.name in tag.techList

    override val uidHex: String get() = tag.uidHex()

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

    override fun readTransit(): TransitResult? = TransitProber.read(AndroidTransitTag(tag))

    override fun hasPaymentApp(): Boolean? = tag.withIsoDep(BANK_TIMEOUT_MILLIS) { EmvReader.hasPaymentApp(it) }

    override fun readBank(): EmvResult? = tag.withIsoDep(BANK_TIMEOUT_MILLIS) { transport ->
        EmvReader.read(transport, LocalDate.now(), ByteArray(4).also(random::nextBytes))
    }

    override fun erase(): NdefWriteResult = eraseNdef(tag)

    override fun lock(): NdefWriteResult = lockNdef(tag)

    override fun setPassword(password: ByteArray): PasswordResult = tag.withType2Link { setType2Password(password, it) }

    override fun clearPassword(password: ByteArray): PasswordResult = tag.withType2Link { clearType2Password(password, it) }

    private companion object {
        /** 有的卡算「取处理选项」要几百毫秒，系统默认的超时偏短。 */
        const val BANK_TIMEOUT_MILLIS = 3000
        val random = SecureRandom()
    }
}
