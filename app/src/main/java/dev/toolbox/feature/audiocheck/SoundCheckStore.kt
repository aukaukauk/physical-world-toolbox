package dev.toolbox.feature.audiocheck

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException

/** 记住上一次测成的频响结果，只留一次。读写都会碰磁盘，不要在主线程上调。 */
interface SoundCheckStore {
    /** 没存过、存的认不出来时为 null。 */
    fun load(): ResponseResult?

    fun save(result: ResponseResult)
}

/** 放在不参加系统备份的目录里：结果只对测它的这台手机有意义，换机恢复数据时不该带过去。 */
class FileSoundCheckStore(context: Context) : SoundCheckStore {
    private val appContext = context.applicationContext
    private val file by lazy { AtomicFile(File(appContext.noBackupFilesDir, "sound_check")) }

    override fun load(): ResponseResult? =
        try {
            SoundCheckCodec.decode(file.readFully().decodeToString())
        } catch (_: IOException) {
            null
        }

    override fun save(result: ResponseResult) {
        val stream = try {
            file.startWrite()
        } catch (_: IOException) {
            return
        }
        try {
            stream.write(SoundCheckCodec.encode(result).encodeToByteArray())
            file.finishWrite(stream)
        } catch (_: IOException) {
            file.failWrite(stream)
        }
    }
}

/**
 * 结果和文本互转：第一行是版本和几项结论，后面一个频段一行，都用空格隔开，没有的数写 `-`。
 * 只用于日志的两项不存。
 */
object SoundCheckCodec {
    private const val VERSION = "1"
    private const val NONE = "-"

    fun encode(r: ResponseResult): String = buildString {
        append(listOf(VERSION, r.bands.size, num(r.upperLimitHz), num(r.nearUltrasoundDb), num(r.highDb), r.clipped, r.gated).joinToString(" "))
        r.bands.forEach { b ->
            append('\n')
            append(listOf(b.lowHz, b.highHz, num(b.relativeDb), b.snrDb, b.valid).joinToString(" "))
        }
    }

    /** 版本不对、缺行、有认不出的数时整份不要。 */
    fun decode(text: String): ResponseResult? {
        val lines = text.lines().map { it.split(' ') }
        val head = lines.first()
        if (head.size != 7 || head[0] != VERSION || head[1].toIntOrNull() != lines.size - 1) return null
        return try {
            ResponseResult(
                bands = lines.drop(1).map { f ->
                    require(f.size == 5)
                    BandLevel(f[0].toDouble(), f[1].toDouble(), optional(f[2]), f[3].toDouble(), f[4].toBooleanStrict())
                },
                upperLimitHz = optional(head[2]),
                nearUltrasoundDb = optional(head[3]),
                highDb = optional(head[4]),
                clipped = head[5].toBooleanStrict(),
                gated = head[6].toBooleanStrict(),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun num(v: Double?): String = v?.toString() ?: NONE

    private fun optional(s: String): Double? = if (s == NONE) null else s.toDouble()
}
