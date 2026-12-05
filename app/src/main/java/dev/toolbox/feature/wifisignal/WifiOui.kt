package dev.toolbox.feature.wifisignal

import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.Locale

/*
 * 按 MAC 地址前三个字节（OUI）查厂商。厂商表是安装包里可选的一个文本文件，没有时功能照常，只是查不到。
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
 * 厂商表：OUI 升序排好的键和对应的厂商名，二分查找。几万条时比哈希表省内存（不用给每个键装箱）。
 * 用 [parseOuiTable] 构造，保证键升序且不重复。
 */
class OuiIndex internal constructor(private val keys: IntArray, private val names: Array<String>) {

    val size: Int get() = keys.size

    fun vendor(oui: Int): String? {
        val i = keys.binarySearch(oui)
        return if (i >= 0) names[i] else null
    }

    companion object {
        val EMPTY = OuiIndex(IntArray(0), emptyArray())
    }
}

/**
 * 厂商表文本 → [OuiIndex]。每行「6 位十六进制 + 制表符 + 厂商名」，前后空白忽略；坏行跳过；同一个前缀出现多次时留第一条。
 */
fun parseOuiTable(lines: Sequence<String>): OuiIndex {
    val map = HashMap<Int, String>()
    for (line in lines) {
        val tab = line.indexOf('\t')
        if (tab < 0) continue
        val key = line.substring(0, tab).trim()
        val name = line.substring(tab + 1).trim()
        if (key.length != 6 || name.isEmpty()) continue
        val oui = key.toIntOrNull(16) ?: continue
        if (oui !in map) map[oui] = name
    }
    val keys = map.keys.toIntArray().also { it.sort() }
    return OuiIndex(keys, Array(keys.size) { map.getValue(keys[it]) })
}

/** 安装包里厂商表的文件名（`assets/` 下）。 */
const val OUI_ASSET = "wifi_oui.tsv"

/**
 * 读安装包里的厂商表。会读盘，调用方放到 IO 线程。文件不存在或读失败返回 [OuiIndex.EMPTY]，不崩。
 */
fun loadOuiTable(context: Context): OuiIndex = try {
    context.assets.open(OUI_ASSET).bufferedReader().useLines(::parseOuiTable)
} catch (e: IOException) {
    Log.i("WifiOui", "没有厂商表或读失败：${e.javaClass.simpleName}")
    OuiIndex.EMPTY
}
