package dev.toolbox.feature.irlibrary

import java.io.IOException

/** 调用方在同一把锁下串行提交。索引每次只改本次涉及的条目，不会顺带把尚未写完的删键写入索引。 */
internal fun IrLibraryStore.add(entry: RemoteEntry, contents: String) {
    val previous = loadIndex()
    if (previous.remotes.size >= MAX_REMOTES || previous.remote(entry.id) != null) {
        throw IOException("编号冲突或列表已满")
    }
    writeRemote(entry.id, contents)
    var committed = false
    try {
        saveIndex(previous.withRemote(entry))
        committed = true
    } finally {
        if (!committed) discard(entry.id)
    }
}

/**
 * 先更新列表，再原子替换按键。索引写不进时旧文件不动；换文件失败时尝试回滚键数和协议。
 * 两个文件不是一笔原子写入。中途进程退出或回滚也失败，重开时仍能按编号读到原来的键。
 */
internal fun IrLibraryStore.edit(entry: RemoteEntry, signals: List<LibrarySignal>?) {
    val previous = loadIndex()
    val original = previous.remote(entry.id) ?: throw IOException("文件已删除")
    val text = signals?.let(::encodeRemoteFile)
    val changed = original != entry
    if (changed) saveIndex(previous.updated(entry.id) { entry })
    if (text == null) return
    var committed = false
    try {
        writeRemote(entry.id, text)
        committed = true
    } finally {
        if (!committed && changed) saveIndex(previous)
    }
}

internal fun IrLibraryStore.remove(id: String) {
    saveIndex(loadIndex().withoutRemote(id))
    discard(id)
}

/** 清单已排除这个编号。原文未能清理时宁可多留文件，也不重新添加条目。 */
private fun IrLibraryStore.discard(id: String) {
    try {
        deleteRemote(id)
    } catch (_: IOException) {
        // 清单里已经没有它了
    } catch (_: RuntimeException) {
        // 存储层拒绝删除
    }
}
