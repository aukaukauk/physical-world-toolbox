package dev.toolbox.core.nfc.apdu

import android.nfc.Tag
import android.nfc.tech.IsoDep
import dev.toolbox.core.nfc.transit.ApduTransport
import dev.toolbox.core.nfc.transit.asApduTransport
import java.io.IOException

/**
 * 连上 [this] 的 IsoDep 跑 [block]，结束时关掉连接。阻塞调用，在 IO 线程上调。
 * 没有 IsoDep、连不上（卡已移开、系统收回了标签）时返回 null；[block] 里的通信错误由它自己处理。
 */
fun <T> Tag.withIsoDep(timeoutMillis: Int, block: (ApduTransport) -> T): T? {
    val iso = IsoDep.get(this) ?: return null
    return try {
        iso.connect()
        iso.timeout = timeoutMillis
        block(iso.asApduTransport())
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
