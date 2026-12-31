package dev.toolbox.core

import java.io.File
import java.io.IOException
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 用 [write] 写出的内容（UTF-8）整个换掉 [target]，所在的文件夹要已经有。
 *
 * 先写同一文件夹里的临时文件，再原子地换过去：写到一半、换到一半进程没了，读到的也是完整的一版。
 * 写不成时抛 [IOException]，原来的内容不动。
 */
@Throws(IOException::class)
fun replaceFile(target: File, write: (Writer) -> Unit) {
    val temporary = File(target.parentFile, target.name + ".tmp")
    try {
        temporary.bufferedWriter(Charsets.UTF_8).use(write)
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(temporary.toPath())
    }
}
