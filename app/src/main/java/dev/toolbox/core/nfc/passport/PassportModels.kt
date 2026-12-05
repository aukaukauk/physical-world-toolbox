package dev.toolbox.core.nfc.passport

/** 读护照的几步，按发生的顺序。 */
enum class PassportStage { AUTH, DG1, SOD, DG2 }

/** 没读成或中途停下的原因。页面按枚举取文案，这里不带文字。 */
enum class PassportFailure {
    /** 不是 ISO 14443-4 的卡（没有 IsoDep）。 */
    NO_ISODEP,

    /** 选不中电子证件的应用。 */
    NOT_PASSPORT,

    /** 认证没通过：多半是三项填错了。 */
    BAC_REJECTED,

    /** 通信断了，多半是移开了。 */
    LOST,

    /** 安全报文出错：芯片回的不是加密的应答，或应答的校验码不对。 */
    SM_ERROR,

    /** 文件太大，两字节偏移读不完。 */
    TOO_LARGE,

    /** 芯片在安全报文里拒绝了选文件或读文件（带状态字）。 */
    REFUSED,

    /** 读到的文件格式不对，解析不了。 */
    BAD_DATA,
}

/** 协议各层抛出的失败，由 [PassportReader] 统一接住，变成 [PassportResult]。 */
class PassportException(val reason: PassportFailure, val sw: Int? = null) : Exception(reason.name)

/**
 * DG1 的内容：机读码原文（按行切好）和拆出来的字段（只有护照的两行 44 字符格式才拆）。
 */
data class Dg1(val mrz: String, val lines: List<String>, val fields: MrzFields?)

/**
 * 读到的文件。[dg1Bytes]、[sod]、[dg2] 是文件的全部原始字节（核对哈希要原样字节），没读到的为 null。
 * 内容只在内存里，不落盘、不打日志。
 */
class PassportData(
    val dg1: Dg1,
    val dg1Bytes: ByteArray,
    val sod: ByteArray? = null,
    val dg2: ByteArray? = null,
)

/**
 * 读取进度：正在做 [stage]；读文件时 [done] / [total] 是这个文件已读和总字节数（还不知道总长时 total 为 0）。
 * [data] 是到这一刻为止读完的文件，读完 DG1 之前为 null。
 */
data class PassportProgress(val stage: PassportStage, val done: Int = 0, val total: Int = 0, val data: PassportData? = null)

sealed interface PassportResult {
    /**
     * 至少读到了 DG1。[stoppedAt] 不为 null 时表示在那一步停下了（原因 [stopReason]，芯片给了状态字时带 [stopSw]），
     * 之前读完的文件照样有效。
     */
    data class Read(
        val data: PassportData,
        val stoppedAt: PassportStage? = null,
        val stopReason: PassportFailure? = null,
        val stopSw: Int? = null,
    ) : PassportResult

    /** DG1 都没读到。[paceAdvertised]：芯片声明支持 PACE（有 EF.CardAccess）。 */
    data class Failed(val reason: PassportFailure, val sw: Int? = null, val paceAdvertised: Boolean = false) : PassportResult
}
