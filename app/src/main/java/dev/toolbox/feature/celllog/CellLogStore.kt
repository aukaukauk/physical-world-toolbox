package dev.toolbox.feature.celllog

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** 收集簿的存取。两个方法都是磁盘操作，在 IO 线程调。 */
internal interface CellLogStore {
    /** 读收集簿；文件不存在时是空簿。 */
    fun load(): LoadResult

    /** 整本写回去。失败时抛 [IOException]。 */
    fun save(book: CellLogBook)

    /** 读不出来的旧文件改名留底，让出位置另起一本。失败时抛 [IOException]。 */
    fun discard()
}

/**
 * 存在一个文本文件里（格式见 [CellLogCodec]）。写时先写旁边的临时文件、确认落盘后再改名：写到一半断电不会弄坏原来那份，
 * 改名后不久断电也不会留下一份内容还没写到盘上的新文件。
 */
internal class FileCellLogStore(private val file: File) : CellLogStore {

    override fun load(): LoadResult {
        if (!file.exists()) return LoadResult.Loaded(CellLogBook())
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (_: IOException) {
            return LoadResult.Unreadable
        }
        return CellLogCodec.decode(text)
    }

    override fun save(book: CellLogBook) {
        val dir = file.parentFile
        if (dir != null && !dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建目录")
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(CellLogCodec.encode(book).toByteArray(Charsets.UTF_8))
            // 改名只换目录项；内容要先落盘，否则断电后改过名的文件可能是空的
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("无法替换收集簿文件")
        }
    }

    override fun discard() {
        if (!file.exists()) return
        // 只留最近一份坏文件，免得反复另起时越堆越多
        val bad = File(file.path + ".bad")
        if (bad.exists() && !bad.delete()) throw IOException("无法删除上一份留底")
        if (!file.renameTo(bad)) throw IOException("无法把收集簿文件改名留底")
    }

    companion object {
        /**
         * 放在 `noBackupFilesDir`：记录带位置历史，页面上说「只存本机」。AndroidManifest 允许备份、也没有备份规则，
         * 放在 `filesDir` 会进系统的云备份。
         */
        fun of(context: Context): FileCellLogStore =
            FileCellLogStore(File(File(context.applicationContext.noBackupFilesDir, "celllog"), "cells.tsv"))
    }
}
