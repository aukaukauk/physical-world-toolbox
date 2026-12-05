package dev.toolbox.core.nfc.transit

/**
 * 香港八达通（系统码 8008）的只读查询：只有余额。交易记录不认证读不到，不试。
 *
 * 余额块前 4 字节是高字节在前的无符号数，单位 0.1 港元，减去一个固定值才是余额，结果可以是负数（欠款）。
 * 这个固定值以前是 350、后来是 500，卡上没有字段能看出一张卡用的是哪个：统一按 500 算，页面每次都写明。
 */
internal object OctopusReader : FelicaCardReader {
    override val systemCode = 0x8008

    override val scheme = TransitScheme.OCTOPUS

    override val mayIgnoreSystemCodeRequest = true

    /** 余额，1 块。 */
    private const val SERVICE_BALANCE = 0x0117

    /** 只有余额这一帧，它就是认出卡以后要读的第一部分，所以不看 [outOfTime]。 */
    override fun read(felica: FelicaTransport, idm: ByteArray, outOfTime: () -> Boolean): TransitResult {
        val read = felica.readBlocks(idm, SERVICE_BALANCE, 0, 1, batch = 1)
        val block = read.blocks.firstOrNull()
        if (block == null) {
            val cause = checkNotNull(read.gap)
            if (cause == TransitGap.Cause.LOST) return TransitResult.Lost(scheme)
            // 除了余额没有别的部分：其余部分没有缺口
            return TransitResult.Failed(scheme, TransitGap(TransitPart.BALANCE, cause, read.flags), otherGaps = emptyList())
        }
        val balance = octopusBalance(block)
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = scheme,
                    cardNumber = null,
                    balanceMinor = balance,
                    validFrom = null,
                    validUntil = null,
                    transactions = emptyList(),
                    gaps = listOfNotNull(
                        TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE).takeIf { balance == null },
                    ),
                    notices = listOf(TransitNotice.OCTOPUS_OFFSET),
                ),
            ),
        )
    }
}

/** 卡里存的数减去它才是余额（单位 0.1 港元）。存的数是 0 时余额是 −50.0 港元，即欠款。 */
internal const val OCTOPUS_BALANCE_OFFSET = 500L

/**
 * 余额的合理范围（0.1 港元）。下限是存的数为 0 时；上限 1 万港元是宽松值（没有资料给出储值上限），
 * 只用来挡偏移读错时那种离谱的数。
 */
internal val OCTOPUS_BALANCE_RANGE = -OCTOPUS_BALANCE_OFFSET..100_000L

/** 余额块 → 余额（0.1 港元）。前 4 字节按无符号读：最高位是 1 时是很大的正数，不会变成负的余额。超出合理范围为 null。 */
internal fun octopusBalance(block: ByteArray): Long? {
    require(block.size == FELICA_BLOCK_SIZE)
    val stored = (0 until 4).fold(0L) { value, i -> (value shl 8) or (block[i].toLong() and 0xFF) }
    return (stored - OCTOPUS_BALANCE_OFFSET).takeIf { it in OCTOPUS_BALANCE_RANGE }
}
