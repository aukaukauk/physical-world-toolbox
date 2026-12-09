package dev.toolbox.feature.irlibrary

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** 导入的文件最大多少字节：遥控器文件一般几到几十 KB，再大不像是遥控器文件。 */
const val MAX_IMPORT_BYTES = 512 * 1024

/**
 * 码库的存储：一份索引，加上每个遥控器导入时的原文。所有方法都在后台线程调用。
 * 测试里换成内存实现；以后换存储做法时页面不用动。
 */
interface IrLibraryStore {
    /** 读索引；还没有时是空索引。 */
    fun loadIndex(): LibraryIndex

    fun saveIndex(index: LibraryIndex)

    /** 读一个遥控器的原文；文件没了或读不了时为 null。 */
    fun readRemote(id: String): String?

    /** 写一个遥控器的原文；已有的整个换掉。 */
    fun writeRemote(id: String, text: String)

    fun deleteRemote(id: String)
}

/**
 * 存在应用私有目录 `irlibrary/` 下：原文 `r_<编号>.txt`，索引 `index.txt`。
 * 写索引先写临时文件再改名，写到一半被杀掉也不会留下半个索引。清除应用数据会一起清掉。
 */
class FileIrLibraryStore(context: Context) : IrLibraryStore {
    private val dir by lazy { File(context.applicationContext.filesDir, "irlibrary") }
    private val indexFile get() = File(dir, "index.txt")

    override fun loadIndex(): LibraryIndex {
        val file = indexFile
        if (!file.isFile) return LibraryIndex()
        return try {
            decodeIndex(file.readText(Charsets.UTF_8))
        } catch (_: IOException) {
            LibraryIndex()
        }
    }

    override fun saveIndex(index: LibraryIndex) {
        dir.mkdirs()
        val tmp = File(dir, "index.tmp")
        tmp.writeText(encodeIndex(index), Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            // 有的文件系统不允许改名覆盖已有文件：先删再改
            indexFile.delete()
            if (!tmp.renameTo(indexFile)) throw IOException("rename failed")
        }
    }

    override fun readRemote(id: String): String? = try {
        remoteFile(id).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    } catch (_: IOException) {
        null
    }

    override fun writeRemote(id: String, text: String) {
        dir.mkdirs()
        val tmp = File(dir, "r_$id.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        val target = remoteFile(id)
        if (!tmp.renameTo(target)) {
            // 改过的遥控器要覆盖已有的原文；有的文件系统不允许改名覆盖：先删再改
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("rename failed")
        }
    }

    override fun deleteRemote(id: String) {
        remoteFile(id).delete()
    }

    private fun remoteFile(id: String) = File(dir, "r_$id.txt")
}

/** 用户选的一个文件：显示名和内容。方法在后台线程调用；读不了时抛 [IOException] 或 [SecurityException]。 */
interface ImportDocument {
    /** 文件的显示名；取不到时为 null。 */
    fun displayName(): String?

    /** 读全部内容；超过 [limit] 字节时立即停下并返回 null。 */
    fun readBytes(limit: Int): ByteArray?
}

/** 系统文件选择器给的文件。读完即用，不拿持久授权。 */
class ContentImportDocument(private val resolver: ContentResolver, private val uri: Uri) : ImportDocument {
    override fun displayName(): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    override fun readBytes(limit: Int): ByteArray? {
        val input = resolver.openInputStream(uri) ?: throw IOException("no stream")
        return input.use { readCapped(it, limit) }
    }
}

/**
 * 用 8 KB 的缓冲循环读进内存，超过 [limit] 字节立即停下并返回 null。
 * 不用 `InputStream.readNBytes` / `readAllBytes`：那是 API 33 才有的。
 */
fun readCapped(input: InputStream, limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (out.size() + n > limit) return null
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
