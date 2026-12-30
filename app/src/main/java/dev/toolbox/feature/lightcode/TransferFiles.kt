package dev.toolbox.feature.lightcode

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.toolbox.core.export.Exports
import java.io.File
import java.io.IOException
import java.io.InputStream

/** 读一个选中的文件的结果。 */
sealed interface FileRead {
    /** [data] 读完后不再改。 */
    class Ok(val name: String, val data: ByteArray) : FileRead

    /** 超过上限，没读完。 */
    data class TooLarge(val name: String) : FileRead

    /** 打不开、读到一半出错、没有权限。 */
    data object Unreadable : FileRead
}

/** 收到的文件放到哪里。ViewModel 只认这个接口，测试里写进临时目录。 */
fun interface ReceivedFileStore {
    /** 写出 [data]，返回写好的文件。磁盘操作，在 IO 线程上调用；失败时抛 [IOException]。 */
    fun write(name: String, data: ByteArray): File
}

/**
 * 读最多 [limit] 字节；多于 [limit] 时返回 null（只多读一个字节就停，不把大文件整个读进来）。纯函数。
 */
fun readAtMost(input: InputStream, limit: Int): ByteArray? {
    val buffer = ByteArray(limit + 1)
    var total = 0
    while (total < buffer.size) {
        val n = input.read(buffer, total, buffer.size - total)
        if (n < 0) break
        total += n
    }
    return if (total > limit) null else buffer.copyOf(total)
}

/**
 * 文件进出的安卓部分：用系统文件选择器给的地址读文件（不申请存储权限）、把收到的文件写进缓存目录的
 * `exports/`（24 小时后清掉）、复制到「保存到…」选的位置。都是磁盘操作，在 IO 线程上调用。
 */
class AndroidTransferFiles(context: Context) : ReceivedFileStore {
    private val app = context.applicationContext

    fun read(uri: Uri): FileRead = try {
        val name = displayName(uri) ?: uri.lastPathSegment ?: TransferContainer.FALLBACK_NAME
        val input = app.contentResolver.openInputStream(uri) ?: return FileRead.Unreadable
        input.use { readAtMost(it, TransferContainer.MAX_DATA_BYTES) }
            ?.let { FileRead.Ok(name, it) }
            ?: FileRead.TooLarge(name)
    } catch (_: IOException) {
        FileRead.Unreadable
    } catch (_: SecurityException) {
        FileRead.Unreadable
    } catch (_: IllegalArgumentException) {
        FileRead.Unreadable
    } catch (_: IllegalStateException) {
        FileRead.Unreadable
    }

    override fun write(name: String, data: ByteArray): File =
        Exports.newFile(app, safeFileName(name), apart = true).also { it.writeBytes(data) }

    fun copyTo(file: File, target: Uri) = Exports.copyTo(app.contentResolver, file, target)

    private fun displayName(uri: Uri): String? =
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column)?.takeIf { it.isNotBlank() } else null
        }
}
