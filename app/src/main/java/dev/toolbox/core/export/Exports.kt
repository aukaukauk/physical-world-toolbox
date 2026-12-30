package dev.toolbox.core.export

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 工具导出的一次性文件（WAV、传感器清单……）：先写进缓存目录的 `exports/`，再交给系统分享面板，
 * 或者复制到用户用「保存到…」（`ACTION_CREATE_DOCUMENT`）选的位置。
 *
 * 和录制记录的 CSV 共用一个 FileProvider（清单里的 `<包名>.records`，路径在 `res/xml/record_paths.xml`）。
 * 录制记录本身的分享在 `core/record/RecordExport.kt`，不走这里；另存用的也是 [copyTo]。
 *
 * 都是磁盘操作，在 IO 线程上调用。
 */
object Exports {

    /**
     * 在 `exports/` 里准备一个空位置，调用方自己往返回的文件里写。同名的旧文件会被覆盖；
     * 放了超过 [KEEP_MILLIS] 的旧导出顺手删掉（分享出去的文件接收方当时就读完了）。
     *
     * @param fileName 文件名（带扩展名），用 [exportFileName] 生成。
     * @param apart 名字是别人起的，会重：单独放一个目录，不覆盖先来的同名文件，看到的名字也不变。
     */
    fun newFile(context: Context, fileName: String, nowMillis: Long = System.currentTimeMillis(), apart: Boolean = false): File =
        prepareFile(context.cacheDir, fileName, nowMillis, apart)

    private fun prepareFile(cache: File, fileName: String, nowMillis: Long, apart: Boolean): File {
        if (apart) require(fileName.isNotEmpty() && fileName != "." && fileName != ".." && File(fileName).name == fileName)
        val root = prepare(cache, nowMillis)
        return File(if (apart) Files.createTempDirectory(root.toPath(), RECEIVED).toFile() else root, fileName)
    }

    /**
     * 接收的文件名由发送方决定，不能像一次性生成的导出那样以名字作为身份。
     * 每次独占一个目录，文件名和扩展名仍照常显示。同名的旧接收即使晚写完也碰不到这一份。
     */
    internal fun receive(cache: File, fileName: String, bytes: ByteArray, nowMillis: Long = System.currentTimeMillis()): File {
        val file = prepareFile(cache, fileName, nowMillis, apart = true)
        var done = false
        try {
            file.writeBytes(bytes)
            done = true
            return file
        } finally {
            if (!done) {
                file.delete()
                file.parentFile?.delete()
            }
        }
    }

    private fun prepare(cache: File, nowMillis: Long): File {
        val dir = File(cache, DIR)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("无法创建导出目录")
        dir.listFiles()?.forEach { old ->
            if (nowMillis - old.lastModified() > KEEP_MILLIS) {
                // 只清理由这里建的单层接收目录。短期内发生重写的文件也要等够保留期。
                if (old.isDirectory && (old.name.startsWith(RECEIVED) || old.name.startsWith("in"))) {
                    old.listFiles()?.forEach { file ->
                        if (file.isFile && nowMillis - file.lastModified() > KEEP_MILLIS) file.delete()
                    }
                }
                old.delete()
            }
        }
        return dir
    }

    /** [file]（[newFile] 或 [receive] 给的位置）给别的应用用的地址。 */
    fun uriOf(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.records", file, file.name)

    /** 分享 [file]（[newFile] 或 [receive] 给的位置）。接收的应用拿到临时的只读授权，看到的文件名就是 [file] 的名字。 */
    fun shareIntent(context: Context, file: File, mimeType: String): Intent {
        val uri = uriOf(context, file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * 把 [file] 复制到 `ACTION_CREATE_DOCUMENT` 选中的位置。中途写不下去（多半是空间不够）时删掉写了一半的：
     * 名字看着正常，内容不全，还占着地方。
     */
    fun copyTo(resolver: ContentResolver, file: File, target: Uri) {
        file.inputStream().use { input ->
            val output = resolver.openOutputStream(target, "wt") ?: throw IOException("无法打开目标文件")
            try {
                output.use { input.copyTo(it) }
            } catch (error: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, target) }
                throw error
            }
        }
    }

    private const val DIR = "exports"
    private const val RECEIVED = ".received-"
    private const val KEEP_MILLIS = 24L * 60 * 60 * 1000
}

private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm", Locale.ROOT)
private val invalidNameChars = Regex("""[\p{Cntrl}<>:"/\\|?*]+""")

/**
 * 导出文件名：「标题_20261203_2305.扩展名」。标题里文件系统不认的字符换成下划线，最多留 55 个字
 * （给日期和扩展名留出余地，长的中文标题不会超出文件名的字节上限）；标题空了用「导出」。纯函数。
 *
 * @param extension 扩展名，不带点。
 */
fun exportFileName(
    title: String,
    extension: String,
    epochMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val cleaned = title.replace(invalidNameChars, "_").trim(' ', '.', '_')
    val short = cleaned.codePoints().limit(55).toArray().let { String(it, 0, it.size) }.ifEmpty { "导出" }
    val time = stamp.format(Instant.ofEpochMilli(epochMillis).atZone(zone))
    return "${short}_$time.$extension"
}
