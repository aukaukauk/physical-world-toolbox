package dev.toolbox.feature.bankcard

import android.nfc.Tag
import android.nfc.tech.IsoDep
import dev.toolbox.core.nfc.apdu.withIsoDep
import dev.toolbox.core.nfc.emv.EmvReader
import dev.toolbox.core.nfc.emv.EmvResult
import java.security.SecureRandom
import java.time.LocalDate

/** 一张贴上来的卡。阻塞调用，在 IO 线程上调；单元测试里用假的实现代替系统的 [Tag]。 */
interface BankCardHandle {
    val hasIsoDep: Boolean

    /** 连上 IsoDep 读一遍；连不上时为 null。 */
    fun read(): EmvResult?
}

/** 系统 [Tag] 的实现。 */
internal class AndroidBankCardHandle(private val tag: Tag) : BankCardHandle {
    override val hasIsoDep: Boolean get() = IsoDep::class.java.name in tag.techList

    override fun read(): EmvResult? = tag.withIsoDep(TIMEOUT_MILLIS) { transport ->
        val unpredictable = ByteArray(4).also(random::nextBytes)
        EmvReader.read(transport, LocalDate.now(), unpredictable)
    }

    private companion object {
        /** 有的卡算「取处理选项」要几百毫秒，系统默认的超时偏短。 */
        const val TIMEOUT_MILLIS = 3000
        val random = SecureRandom()
    }
}
