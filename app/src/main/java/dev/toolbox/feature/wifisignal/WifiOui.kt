package dev.toolbox.feature.wifisignal

import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.Locale

/*
 * 按 MAC 地址前三个字节（OUI）查厂商。厂商表是安装包里的一个文本文件（[OUI_ASSET]），由 tools/build_wifi_oui.py
 * 从 IEEE 公开的登记表转来；要更新就重新转一份。
 * 除了 [loadOuiTable] 都是纯计算，单元测试覆盖。
 */

/** MAC 地址里和 OUI 有关的计算。 */
object OuiMath {

    /** 第一字节里的「本地管理」位：随机地址、路由器派生出来的副地址都带这一位，不是登记过的厂商前缀。 */
    const val LOCAL_BIT = 0x02_00_00

    /** 「aa:bb:cc:dd:ee:ff」（冒号或横线分隔，大小写都行）→ 6 个字节；格式不对为 null。 */
    fun bytesOf(mac: String?): IntArray? {
        val parts = mac?.trim()?.split(':', '-') ?: return null
        if (parts.size != 6) return null
        val out = IntArray(6)
        for ((i, p) in parts.withIndex()) {
            if (p.length != 2) return null
            out[i] = p.toIntOrNull(16) ?: return null
        }
        return out
    }

    /** 前三字节拼成的 OUI；格式不对为 null。 */
    fun ouiOf(bssid: String?): Int? = bytesOf(bssid)?.let { (it[0] shl 16) or (it[1] shl 8) or it[2] }

    /** 是本地管理地址（第一字节 `and 0x02`）。格式不对的算否。 */
    fun isLocal(bssid: String?): Boolean = ouiOf(bssid)?.let { it and LOCAL_BIT != 0 } ?: false

    /** 去掉本地管理位以后的 OUI：很多路由器的副地址就是把主地址的这一位置上得来的。 */
    fun withoutLocalBit(oui: Int): Int = oui and LOCAL_BIT.inv()

    /** OUI → 「A4:2B:B0」。 */
    fun ouiText(oui: Int): String = String.format(Locale.ROOT, "%02X:%02X:%02X", (oui shr 16) and 0xFF, (oui shr 8) and 0xFF, oui and 0xFF)
}

/**
 * 厂商表。[text] 就是那个文件的内容，每行「6 位十六进制前缀 + 制表符 + 厂商名」，前缀从小到大、不重复，每行都有换行。
 *
 * 查的时候直接在字节里二分查找：几万行全拆成字符串，第一次点开详情要等一两百毫秒。
 */
class OuiIndex(private val text: ByteArray) {

    fun vendor(oui: Int): String? {
        var from = 0
        var to = text.size
        while (from < to) {
            // 正中间落在哪一行：[start] 是行首，[end] 是行尾的换行
            var start = (from + to) ushr 1
            while (start > from && text[start - 1] != NEW_LINE) start--
            var end = start
            while (text[end] != NEW_LINE) end++
            val prefix = String(text, start, PREFIX_LENGTH, Charsets.US_ASCII).toInt(16)
            when {
                prefix < oui -> from = end + 1
                prefix > oui -> to = start
                else -> return String(text, start + PREFIX_LENGTH + 1, end - start - PREFIX_LENGTH - 1, Charsets.UTF_8)
            }
        }
        return null
    }

    private companion object {
        const val NEW_LINE = '\n'.code.toByte()
        const val PREFIX_LENGTH = 6
    }
}

/** 安装包里厂商表的文件名（`assets/` 下）。 */
const val OUI_ASSET = "wifi_oui.tsv"

/** 读安装包里的厂商表。会读盘，调用方放到 IO 线程。读失败为 null，不崩。 */
fun loadOuiTable(context: Context): OuiIndex? = try {
    OuiIndex(context.assets.open(OUI_ASSET).use { it.readBytes() })
} catch (e: IOException) {
    Log.w("WifiOui", "厂商表读失败", e)
    null
}
