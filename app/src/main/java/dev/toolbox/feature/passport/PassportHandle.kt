package dev.toolbox.feature.passport

import android.graphics.BitmapFactory
import android.nfc.Tag
import android.nfc.tech.IsoDep
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.toolbox.core.nfc.apdu.withIsoDep
import dev.toolbox.core.nfc.passport.PassportProgress
import dev.toolbox.core.nfc.passport.PassportReader
import dev.toolbox.core.nfc.passport.PassportResult
import java.io.ByteArrayInputStream
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.LocalDate
import java.time.ZoneOffset
import javax.security.auth.x500.X500Principal
import kotlin.coroutines.cancellation.CancellationException

/**
 * 一本贴上来的护照，以及读完以后要用系统解的两样东西（证件照、签发证书）。
 * 阻塞调用，在 IO 线程上调；单元测试里用假的实现代替系统的 [Tag]。
 */
interface PassportHandle {
    val hasIsoDep: Boolean

    /** 连上 IsoDep 读一遍；连不上时为 null。[onProgress] 抛出的异常（取消）原样往外抛。 */
    fun read(keyInput: String, onProgress: (PassportProgress) -> Unit): PassportResult?

    /** 从 [offset] 起解 JPEG；解不出时为 null。 */
    fun decodeJpeg(bytes: ByteArray, offset: Int): ImageBitmap? = null

    /** 解 X.509 证书；解不出时为 null。 */
    fun certificate(der: ByteArray): DocSigner? = null
}

/** 系统 [Tag] 的实现。 */
internal class AndroidPassportHandle(private val tag: Tag) : PassportHandle {
    override val hasIsoDep: Boolean get() = IsoDep::class.java.name in tag.techList

    override fun read(keyInput: String, onProgress: (PassportProgress) -> Unit): PassportResult? =
        tag.withIsoDep(TIMEOUT_MILLIS) { transport ->
            val randomBytes = ByteArray(24).also(random::nextBytes)
            PassportReader.read(transport, keyInput, randomBytes, LocalDate.now(), onProgress)
        }

    override fun decodeJpeg(bytes: ByteArray, offset: Int): ImageBitmap? =
        BitmapFactory.decodeByteArray(bytes, offset, bytes.size - offset)?.asImageBitmap()

    override fun certificate(der: ByteArray): DocSigner? = try {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        val key = try {
            cert.publicKey
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        DocSigner(
            subject = cert.subjectX500Principal.getName(X500Principal.RFC1779),
            notAfter = cert.notAfter?.toInstant()?.atOffset(ZoneOffset.UTC)?.toLocalDate(),
            key = key,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // 有的国家用安卓不认的曲线（如 brainpool），证书整张解不出来
        null
    }

    private companion object {
        /** 读大文件时每一块芯片要算一会儿，系统默认的超时偏短。 */
        const val TIMEOUT_MILLIS = 5000
        val random = SecureRandom()
    }
}
