package dev.toolbox.feature.satpass

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** 下载没成的原因。 */
internal enum class DownloadFailure {
    /** 没有网络，或者连不上数据网站。 */
    UNREACHABLE,

    /** 连上了，但网站没有给出空间站的轨道数据。 */
    NO_DATA,
}

internal sealed interface DownloadResult {
    /** 国际空间站、天宫的根数，至少一颗。 */
    data class Ok(val elements: List<Tle>) : DownloadResult

    data class Failed(val reason: DownloadFailure) : DownloadResult
}

/** 从网上取空间站的轨道数据。会一直等到有结果，不要在主线程上调。 */
internal fun interface TleDownload {
    fun fetch(): DownloadResult
}

/**
 * 从 CelesTrak 下载「空间站」一组的根数，只留国际空间站和天宫。整个应用只有这一个文件联网（`ArchitectureRulesTest` 守着）：
 * 只有一个固定网址的 GET，不带位置、机型或任何标识（User-Agent 不用系统默认的那一串，它里面有机型）。
 */
internal class CelesTrakDownload : TleDownload {

    override fun fetch(): DownloadResult {
        val connection = try {
            URL(ADDRESS).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            Log.w(TAG, "open failed", e)
            return DownloadResult.Failed(DownloadFailure.UNREACHABLE)
        }
        return try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "http $code")
                DownloadResult.Failed(DownloadFailure.NO_DATA)
            } else {
                val (bytes, truncated) = connection.inputStream.use { it.readUpTo(MAX_BYTES) }
                SatPassModel.stationsFrom(SatPassModel.decode(bytes, truncated))
            }
        } catch (e: IOException) {
            Log.w(TAG, "download failed", e)
            DownloadResult.Failed(DownloadFailure.UNREACHABLE)
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TAG = "SatPass"
        const val ADDRESS = "https://celestrak.org/NORAD/elements/gp.php?GROUP=stations&FORMAT=tle"
        const val USER_AGENT = "Toolbox"
        const val TIMEOUT_MILLIS = 10_000

        /** 这一组平时只有两三 KB。 */
        const val MAX_BYTES = 256 * 1024
    }
}

/** 读前 [max] 字节；第二项为 true 表示后面还有、被截断了。 */
internal fun InputStream.readUpTo(max: Int): Pair<ByteArray, Boolean> {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(64 * 1024)
    var total = 0
    while (total <= max) {
        val n = read(chunk, 0, minOf(chunk.size, max + 1 - total))
        if (n < 0) break
        out.write(chunk, 0, n)
        total += n
    }
    val bytes = out.toByteArray()
    return if (bytes.size > max) bytes.copyOf(max) to true else bytes to false
}
