package dev.toolbox.core.nfc

import android.nfc.tech.MifareUltralight

/**
 * 一次贴卡里对芯片做的额外检查。Type 2 标签填 [chip] 以外的前几项，FeliCa 只填 [felica]。
 *
 * @property chip 认出的 Type 2 型号；认不出时为 null（仍按能力容器读用户区）。
 * @property signature 原厂签名；没有发读签名命令时为 null。
 * @property counters 单向计数器的值，按计数器编号排；某一个没读到是 null。型号没有计数器、或没有去读时为 null。
 * @property counterDisabled NTAG21x 的读计数没有开启（配置页里关着）。
 * @property protection 密码保护的范围；型号没有密码保护的配置页时为 null。
 * @property dump 按页读到的内存；第一次读就失败时为 null。静态锁定位在第 2 页。
 */
data class ChipInspection(
    val chip: Type2Chip?,
    val signature: SignatureCheck?,
    val counters: List<Int?>?,
    val counterDisabled: Boolean,
    val protection: Protection?,
    val dump: PageDump?,
    val felica: FelicaInfo?,
)

/**
 * 认得出的 Type 2 芯片。[pages] 是要读的页数，[configPage] 是第一个配置页（第 4 个字节是 AUTH0，
 * 下一页首字节是 ACCESS），[counters] 是 READ_CNT 能读的计数器编号。
 * Ultralight C 共 48 页，最后 4 页是密钥、读不出，只读前 44 页。
 */
enum class Type2Chip(val pages: Int, val configPage: Int?, val counters: IntRange?) {
    NTAG213(45, 0x29, 2..2),
    NTAG215(135, 0x83, 2..2),
    NTAG216(231, 0xE3, 2..2),
    UL_EV1_48(20, 0x10, 0..2),
    UL_EV1_128(41, 0x25, 0..2),
    ULTRALIGHT(16, null, null),
    ULTRALIGHT_C(44, null, null),
    ;

    val isNtag: Boolean get() = this == NTAG213 || this == NTAG215 || this == NTAG216
    val isEv1: Boolean get() = this == UL_EV1_48 || this == UL_EV1_128

    /** 有原厂签名（READ_SIG）的型号。 */
    val hasSignature: Boolean get() = isNtag || isEv1
}

/** 密码保护的范围。 */
sealed interface Protection {
    data object Off : Protection

    /** 从第 [page] 页起受保护；[readToo] 为 true 时读也要密码，否则只防写。 */
    data class From(val page: Int, val readToo: Boolean) : Protection

    /** 配置页没读到。 */
    data object Unknown : Protection
}

/**
 * 按页读到的内存。[pages] 每页 4 字节，读不出的页为 null；[firstUnreadable] 是从哪一页起读不出
 * （密码保护或标签移开），全部读到时为 null。
 */
class PageDump(val pages: List<ByteArray?>, val firstUnreadable: Int?) {
    val totalPages: Int get() = pages.size
    val readPages: Int get() = pages.count { it != null }
}

/** FeliCa 的系统码（大端两字节一个）和厂商参数 PMm。 */
class FelicaInfo(val systemCodes: List<Int>, val pmm: ByteArray?)

/** 页里各部分的作用（界面按枚举取文字）。用户数据页没有角色。 */
enum class PageRole { UID, INTERNAL_LOCK, CAPABILITY, DYNAMIC_LOCK, CONFIG, PASSWORD, PASSWORD_ACK, KEY }

const val TYPE2_PAGE_BYTES = 4

/** 一次 READ 读回 4 页。 */
const val TYPE2_READ_PAGES = 4

private const val TYPE2_READ_BYTES = TYPE2_PAGE_BYTES * TYPE2_READ_PAGES
private const val CC_MAGIC = 0xE1
private const val MAX_TYPE2_PAGES = 256

/** Ultralight C 的密钥页（读不出，只在内存里标出来）。 */
val ULTRALIGHT_C_KEY_PAGES: IntRange = 0x2C..0x2F

/**
 * 认型号：有版本响应时按 [versionModel] 同一张表；没有时按系统给的 Ultralight 类型（Android 的
 * `MifareUltralight.TYPE_*`）。版本响应在但表里没有（NTAG210、212 这类）时为 null，交给能力容器定页数。
 * 系统的 Ultralight C 只是按能力容器猜的，[inspectType2] 会先核实再用。
 */
fun type2Chip(version: ByteArray?, ultralightType: Int?): Type2Chip? {
    if (version != null) {
        return when (versionModel(version)) {
            "NTAG213" -> Type2Chip.NTAG213
            "NTAG215" -> Type2Chip.NTAG215
            "NTAG216" -> Type2Chip.NTAG216
            "MIFARE Ultralight EV1 (48 B)" -> Type2Chip.UL_EV1_48
            "MIFARE Ultralight EV1 (128 B)" -> Type2Chip.UL_EV1_128
            else -> null
        }
    }
    return when (ultralightType) {
        MifareUltralight.TYPE_ULTRALIGHT_C -> Type2Chip.ULTRALIGHT_C
        MifareUltralight.TYPE_ULTRALIGHT -> Type2Chip.ULTRALIGHT
        else -> null
    }
}

/** 第 3 页是能力容器（首字节 E1）时，到用户区末尾一共多少页；不是时为 null。 */
fun pagesFromCapabilityContainer(cc: ByteArray?): Int? {
    if (cc == null || cc.size < TYPE2_PAGE_BYTES || cc[0].toInt() and 0xff != CC_MAGIC) return null
    val dataPages = (cc[2].toInt() and 0xff) * 2
    return (TYPE2_READ_PAGES + dataPages).coerceAtMost(MAX_TYPE2_PAGES)
}

/** 要读的起始页：0、4、8…；最后不足 4 页时改读「总页数 − 4」（读过末页会绕回第 0 页）。 */
fun readAddresses(totalPages: Int): List<Int> {
    if (totalPages <= TYPE2_READ_PAGES) return listOf(0)
    return (0 until totalPages step TYPE2_READ_PAGES).map { minOf(it, totalPages - TYPE2_READ_PAGES) }.distinct()
}

/**
 * 逐次收下 READ 的结果拼成 [PageDump]。某次读失败、或认出读回绕回了第 0 页（受密码保护的区域芯片不回 NAK，
 * 而是从第 0 页接着给），从那一页起记为读不出，[add] 返回 false，不要再读。
 */
class PageDumpBuilder(private val totalPages: Int) {
    private val pages = arrayOfNulls<ByteArray>(totalPages)
    private var stoppedAt: Int? = null

    /** 收下从 [address] 起的一次读回；返回还要不要接着读。 */
    fun add(address: Int, bytes: ByteArray?): Boolean {
        if (stoppedAt != null) return false
        if (bytes == null || bytes.size != TYPE2_READ_BYTES) {
            stoppedAt = firstEmptyFrom(address)
            return false
        }
        val chunk = List(TYPE2_READ_PAGES) { bytes.copyOfRange(it * TYPE2_PAGE_BYTES, (it + 1) * TYPE2_PAGE_BYTES) }
        val wrapAt = if (address > 0) wrapIndex(chunk) else null
        val keep = wrapAt ?: TYPE2_READ_PAGES
        for (i in 0 until keep) {
            val page = address + i
            if (page < totalPages && pages[page] == null) pages[page] = chunk[i]
        }
        if (wrapAt != null) {
            stoppedAt = firstEmptyFrom(address + wrapAt)
            return false
        }
        return true
    }

    fun build(): PageDump {
        val first = stoppedAt ?: pages.indexOfFirst { it == null }.takeIf { it >= 0 }
        val list = pages.mapIndexed { i, page -> if (first != null && i >= first) null else page }
        return PageDump(list, first?.takeIf { it < totalPages })
    }

    private fun firstEmptyFrom(page: Int): Int {
        var p = page
        while (p < totalPages && pages[p] != null) p++
        return p
    }

    private fun wrapIndex(chunk: List<ByteArray>): Int? {
        val page0 = pages.getOrNull(0) ?: return null
        val page1 = pages.getOrNull(1)
        for (i in 1 until TYPE2_READ_PAGES) {
            if (!chunk[i].contentEquals(page0)) continue
            val next = chunk.getOrNull(i + 1)
            if (next == null || page1 == null || next.contentEquals(page1)) return i
        }
        return null
    }
}

/** 把一串（起始页, 读回）拼成内存；读回为 null 表示那次读失败。 */
fun assemblePageDump(totalPages: Int, reads: List<Pair<Int, ByteArray?>>): PageDump {
    val builder = PageDumpBuilder(totalPages)
    for ((address, bytes) in reads) {
        if (!builder.add(address, bytes)) break
    }
    return builder.build()
}

/** 配置页里的密码保护：AUTH0 ≥ 总页数为没开；否则看 ACCESS 的最高位（PROT）定读是否也要密码。 */
fun protectionOf(chip: Type2Chip?, dump: PageDump?): Protection? {
    val configPage = chip?.configPage ?: return null
    val config = dump?.pages?.getOrNull(configPage) ?: return Protection.Unknown
    val auth0 = config[3].toInt() and 0xff
    if (auth0 >= chip.pages) return Protection.Off
    val access = dump.pages.getOrNull(configPage + 1) ?: return Protection.Unknown
    return Protection.From(auth0, readToo = access[0].toInt() and ACCESS_PROT != 0)
}

private const val ACCESS_PROT = 0x80
private const val ACCESS_NFC_CNT_EN = 0x10

/** NTAG21x 的 ACCESS 里读计数开没开；配置页没读到时为 null。 */
fun ntagCounterEnabled(chip: Type2Chip?, dump: PageDump?): Boolean? {
    if (chip == null || !chip.isNtag) return null
    val config = chip.configPage ?: return null
    val access = dump?.pages?.getOrNull(config + 1) ?: return null
    return access[0].toInt() and ACCESS_NFC_CNT_EN != 0
}

/** 第 [page] 页的作用；用户数据页为 null。 */
fun pageRole(chip: Type2Chip?, page: Int): PageRole? {
    when (page) {
        0, 1 -> return PageRole.UID
        2 -> return PageRole.INTERNAL_LOCK
        3 -> return PageRole.CAPABILITY
    }
    if (chip == Type2Chip.ULTRALIGHT_C) {
        return when (page) {
            0x28 -> PageRole.DYNAMIC_LOCK
            0x2A, 0x2B -> PageRole.CONFIG
            in ULTRALIGHT_C_KEY_PAGES -> PageRole.KEY
            else -> null
        }
    }
    val config = chip?.configPage ?: return null
    return when (page) {
        config - 1 -> if (chip.isNtag || chip == Type2Chip.UL_EV1_128) PageRole.DYNAMIC_LOCK else null
        config, config + 1 -> PageRole.CONFIG
        config + 2 -> PageRole.PASSWORD
        config + 3 -> PageRole.PASSWORD_ACK
        else -> null
    }
}

/** READ_CNT 的 3 字节响应（低字节在前）；长度不对为 null。 */
fun counterValue(bytes: ByteArray?): Int? {
    if (bytes == null || bytes.size != 3) return null
    return (bytes[0].toInt() and 0xff) or ((bytes[1].toInt() and 0xff) shl 8) or ((bytes[2].toInt() and 0xff) shl 16)
}

/**
 * FeliCa「请求系统码」的响应：`LEN 0D IDm(8) n 系统码(2n)`，LEN 含它自己。格式或长度不对时为空表。
 */
fun parseSystemCodes(response: ByteArray): List<Int> {
    if (response.size < 11 || response[1].toInt() and 0xff != 0x0D) return emptyList()
    val count = response[10].toInt() and 0xff
    val length = 11 + count * 2
    if (response[0].toInt() and 0xff != length || response.size < length) return emptyList()
    return List(count) { i -> ((response[11 + 2 * i].toInt() and 0xff) shl 8) or (response[12 + 2 * i].toInt() and 0xff) }
}

/**
 * 和标签的一条 NfcA 连接。[exchange] 失败（抛异常、芯片回 NAK）时返回 null，长度由调用方核对；
 * 失败后标签回到空闲态，要 [reconnect] 才能接着发命令。
 */
interface ChipLink {
    fun exchange(command: ByteArray): ByteArray?

    /** 断开重连；标签已经移开时返回 false。 */
    fun reconnect(): Boolean
}

/**
 * 对一张 Type 2 标签依次做：核实系统报的 Ultralight C、读签名、按页读内存、读计数器。每一步独立，
 * 失败不连累后面，只有重连失败（标签移开）才就此结束，已拿到的照常返回。
 *
 * @param version GET_VERSION 的 8 字节响应；没有时为 null。
 * @param ultralightType Android 给的 `MifareUltralight.TYPE_*`；不是 Ultralight 时为 null。
 */
fun inspectType2(version: ByteArray?, ultralightType: Int?, uid: ByteArray, link: ChipLink): ChipInspection {
    var alive = true

    fun send(command: ByteArray, expected: Int): ByteArray? {
        if (!alive) return null
        val reply = link.exchange(command)
        if (reply != null && reply.size == expected) return reply
        alive = link.reconnect()
        return null
    }

    // 系统看能力容器的容量就报 Ultralight C，格式化过的 NTAG203 也是这样。发认证的第一步核实：
    // 真的 Ultralight C 回 AF 加 8 字节（随后重连，把做了一半的认证丢掉），别的芯片回 NAK，按认不出型号处理
    val chip = type2Chip(version, ultralightType)?.let { hinted ->
        if (hinted != Type2Chip.ULTRALIGHT_C) return@let hinted
        val confirmed = send(byteArrayOf(AUTHENTICATE, 0x00), ULTRALIGHT_C_AUTH_REPLY_BYTES)?.let { reply ->
            alive = link.reconnect()
            reply[0] == AUTH_CONTINUE
        } ?: false
        hinted.takeIf { confirmed }
    }

    var signature: SignatureCheck? = null
    var signatureReply: ByteArray? = null
    if (chip?.hasSignature == true || version?.getOrNull(1)?.toInt() == NXP_VENDOR) {
        signatureReply = send(byteArrayOf(READ_SIG, 0x00), ORIGINALITY_SIGNATURE_BYTES)
        if (signatureReply == null) signature = if (alive) SignatureCheck.NoSignature else SignatureCheck.Interrupted
    }

    var dump: PageDump? = null
    if (alive) {
        val first = send(byteArrayOf(READ, 0x00), TYPE2_READ_BYTES)
        if (first != null) {
            val total = chip?.pages
                ?: pagesFromCapabilityContainer(first.copyOfRange(3 * TYPE2_PAGE_BYTES, TYPE2_READ_BYTES))
                ?: TYPE2_READ_PAGES
            val builder = PageDumpBuilder(total)
            var more = builder.add(0, first)
            for (address in readAddresses(total).drop(1)) {
                if (!more) break
                more = builder.add(address, send(byteArrayOf(READ, address.toByte()), TYPE2_READ_BYTES))
            }
            dump = builder.build()
        }
    }

    var counters: List<Int?>? = null
    var counterDisabled = false
    val counterRange = chip?.counters
    if (counterRange != null && alive) {
        // 读计数没开时 NTAG 对 READ_CNT 回 NAK，所以配置里关着就不发；配置页读不到（有读保护）时照发，
        // 回 NAK 也只记「读不到」：可能是没开，也可能是计数器要密码
        if (ntagCounterEnabled(chip, dump) == false) {
            counterDisabled = true
        } else {
            counters = counterRange.map { n -> counterValue(send(byteArrayOf(READ_CNT, n.toByte()), 3)) }
        }
    }

    // 验签全是大数运算，不用标签在场：放到要读的都读完以后，免得算的时候标签还得贴着
    signatureReply?.let { signature = verifyOriginality(uid, it) }

    return ChipInspection(
        chip = chip,
        signature = signature,
        counters = counters,
        counterDisabled = counterDisabled,
        protection = protectionOf(chip, dump),
        dump = dump,
        felica = null,
    )
}

private const val READ: Byte = 0x30
private const val READ_SIG: Byte = 0x3C
private const val READ_CNT: Byte = 0x39
private const val AUTHENTICATE: Byte = 0x1A
private const val AUTH_CONTINUE: Byte = 0xAF.toByte()
private const val ULTRALIGHT_C_AUTH_REPLY_BYTES = 9
private const val NXP_VENDOR = 0x04
