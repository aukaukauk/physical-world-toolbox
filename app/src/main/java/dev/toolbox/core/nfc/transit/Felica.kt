package dev.toolbox.core.nfc.transit

import kotlin.coroutines.cancellation.CancellationException

/*
 * FeliCa 的几种帧和应答，按系统 NfcF.transceive 收发的样子：第一个字节是长度（把自己也算进去），
 * 不带同步码和校验。只用到不加密的读，不发任何认证或写命令。
 */

/** IDm 的长度。 */
internal const val FELICA_IDM_SIZE = 8

/** 一块的长度。 */
internal const val FELICA_BLOCK_SIZE = 16

/** 一帧最多读几块。一次能读几块取决于芯片，常见的上限是 12；卡不接受时 [readBlocks] 会改成一块一帧。 */
internal const val FELICA_MAX_BLOCKS_PER_FRAME = 12

/** 读出错时状态标志 2 的一个值：块号超出这个服务分到的块数。 */
internal const val FELICA_BLOCK_OUT_OF_RANGE = 0xA8

private const val CMD_POLL = 0x00
private const val CMD_REQUEST_SYSTEM_CODE = 0x0C
private const val CMD_READ = 0x06

/** 轮询的请求码：应答里附带被选中系统的系统码。 */
private const val POLL_WITH_SYSTEM_CODE = 0x01

/** 轮询应答：长度、应答码、IDm 8 字节、PMm 8 字节、系统码 2 字节。 */
private const val POLL_RESPONSE_SIZE = 20

/** 读出错的应答：长度、应答码、IDm 8 字节、两个状态标志。 */
private const val READ_ERROR_SIZE = 12

/** 读成功的应答在块数据之前的部分：长度、应答码、IDm、两个状态标志、块数。 */
private const val READ_HEADER_SIZE = 13

/** 轮询应答里的 IDm 和被选中系统的系统码。IDm 第一个字节的高 4 位是系统号，换了系统就变。 */
internal class FelicaPolled(val idm: ByteArray, val systemCode: Int)

/** 对某个系统的轮询：`06 00 <系统码高字节> <低字节> 01 00`，系统码大端，只开一个时间槽。 */
internal fun felicaPollFrame(systemCode: Int): ByteArray = byteArrayOf(
    6, CMD_POLL.toByte(), (systemCode ushr 8).toByte(), systemCode.toByte(), POLL_WITH_SYSTEM_CODE.toByte(), 0,
)

/** 轮询的应答：20 字节、长度字节对、应答码是 01。格式不对为 null。 */
internal fun parseFelicaPoll(response: ByteArray): FelicaPolled? {
    if (response.size != POLL_RESPONSE_SIZE) return null
    if (response.u8(0) != response.size || response.u8(1) != CMD_POLL + 1) return null
    return FelicaPolled(response.copyOfRange(2, 2 + FELICA_IDM_SIZE), (response.u8(18) shl 8) or response.u8(19))
}

/** 「请求系统码」：`0A 0C IDm`。应答用 [dev.toolbox.core.nfc.parseSystemCodes] 解析。 */
internal fun felicaRequestSystemCodeFrame(idm: ByteArray): ByteArray {
    require(idm.size == FELICA_IDM_SIZE)
    return byteArrayOf(10, CMD_REQUEST_SYSTEM_CODE.toByte()) + idm
}

/**
 * 不加密读一个服务的几块：`<14+2k> 06 IDm 01 <服务码低字节> <高字节> <k> (80 <块号>)×k`。
 * 服务码在帧里是低字节在前；块号只用一个字节的写法，所以只能是 0 到 255。
 */
internal fun felicaReadFrame(idm: ByteArray, service: Int, blocks: List<Int>): ByteArray {
    require(idm.size == FELICA_IDM_SIZE)
    require(blocks.size in 1..FELICA_MAX_BLOCKS_PER_FRAME && blocks.all { it in 0..0xFF })
    val frame = ByteArray(14 + 2 * blocks.size)
    frame[0] = frame.size.toByte()
    frame[1] = CMD_READ.toByte()
    idm.copyInto(frame, 2)
    frame[10] = 1
    frame[11] = service.toByte()
    frame[12] = (service ushr 8).toByte()
    frame[13] = blocks.size.toByte()
    blocks.forEachIndexed { i, block ->
        frame[14 + 2 * i] = 0x80.toByte()
        frame[15 + 2 * i] = block.toByte()
    }
    return frame
}

/** 读一个服务的应答。 */
internal sealed interface FelicaRead {
    /** 读到了，每块 16 字节，按请求的顺序。 */
    class Blocks(val data: List<ByteArray>) : FelicaRead

    /** 卡回了出错的状态标志（标志 1 不是 0）。 */
    data class Refused(val flag1: Int, val flag2: Int) : FelicaRead {
        /** 放进 [TransitGap.sw] 的写法：标志 1 × 256 + 标志 2。 */
        val flags: Int get() = (flag1 shl 8) or flag2
    }

    /** 长度、应答码或 IDm 不对。 */
    data object Malformed : FelicaRead
}

/**
 * 按顺序检查读的应答：长度字节等于实际长度；应答码是 07；IDm 和请求里的完全相同；
 * 出错时正好 12 字节、标志 1 不是 0；成功时正好 13 + 16k 字节、k 至少是 1。任何一条不过都是 [FelicaRead.Malformed]。
 */
internal fun parseFelicaRead(response: ByteArray, idm: ByteArray): FelicaRead {
    if (response.isEmpty() || response.u8(0) != response.size) return FelicaRead.Malformed
    if (response.size < 2 || response.u8(1) != CMD_READ + 1) return FelicaRead.Malformed
    if (response.size < READ_ERROR_SIZE) return FelicaRead.Malformed
    if (!response.copyOfRange(2, 2 + FELICA_IDM_SIZE).contentEquals(idm)) return FelicaRead.Malformed
    val flag1 = response.u8(10)
    val flag2 = response.u8(11)
    if (flag1 != 0) {
        return if (response.size == READ_ERROR_SIZE) FelicaRead.Refused(flag1, flag2) else FelicaRead.Malformed
    }
    if (response.size < READ_HEADER_SIZE) return FelicaRead.Malformed
    val count = response.u8(12)
    if (count < 1 || response.size != READ_HEADER_SIZE + FELICA_BLOCK_SIZE * count) return FelicaRead.Malformed
    return FelicaRead.Blocks(
        List(count) { i ->
            val start = READ_HEADER_SIZE + FELICA_BLOCK_SIZE * i
            response.copyOfRange(start, start + FELICA_BLOCK_SIZE)
        },
    )
}

/**
 * 收发一帧。取消照常抛出；别的异常一律换成 [CardLostException]，原异常（可能带着卡的字节）不往外带。
 */
internal fun FelicaTransport.exchange(frame: ByteArray): ByteArray = try {
    transceive(frame)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (lost: CardLostException) {
    throw lost
} catch (failure: Exception) {
    throw CardLostException(failure)
}

/**
 * [readBlocks] 读到的块和它停下的原因。[gap] 为 null 是正常读完；[flags] 只在 [gap] 是
 * [TransitGap.Cause.REFUSED] 时有值，是「状态标志 1 × 256 + 状态标志 2」。
 */
internal class FelicaBlocks(val blocks: List<ByteArray>, val gap: TransitGap.Cause?, val flags: Int?)

/**
 * 读一个服务的第 [first] 块起 [count] 块。先按 [batch] 块一帧读（最多 12）；卡不接受多块时自动改成一块一帧。
 *
 * - 每帧读到的块交给 [keepGoing]，它返回 false 就停。
 * - 一帧多块被拒绝（不管标志 2 是什么）：从同一个起始块改成一块一帧接着读，这次调用里不再回到多块。
 * - 一块一帧被拒绝：一块都还没读到 → 记 REFUSED；已经读到过、标志 2 是「块号超出范围」→ 正常读完；
 *   别的标志 → 记 REFUSED。
 * - 应答格式不对记 MALFORMED，通信断了记 LOST。已经读到的块都留着。
 */
internal fun FelicaTransport.readBlocks(
    idm: ByteArray,
    service: Int,
    first: Int,
    count: Int,
    batch: Int,
    keepGoing: (List<ByteArray>) -> Boolean = { true },
): FelicaBlocks {
    val read = mutableListOf<ByteArray>()
    var perFrame = batch.coerceIn(1, FELICA_MAX_BLOCKS_PER_FRAME)
    while (read.size < count) {
        val start = first + read.size
        val size = minOf(perFrame, count - read.size)
        val response = try {
            exchange(felicaReadFrame(idm, service, List(size) { start + it }))
        } catch (_: CardLostException) {
            return FelicaBlocks(read, TransitGap.Cause.LOST, null)
        }
        when (val reply = parseFelicaRead(response, idm)) {
            is FelicaRead.Blocks -> {
                // 回的块数和要的不一样，也是格式不对
                if (reply.data.size != size) return FelicaBlocks(read, TransitGap.Cause.MALFORMED, null)
                read += reply.data
                if (!keepGoing(reply.data)) break
            }
            is FelicaRead.Refused -> {
                if (size > 1) {
                    perFrame = 1
                    continue
                }
                // 读过几块以后才报块号超出范围：这个服务就这么多块
                if (read.isNotEmpty() && reply.flag2 == FELICA_BLOCK_OUT_OF_RANGE) break
                return FelicaBlocks(read, TransitGap.Cause.REFUSED, reply.flags)
            }
            FelicaRead.Malformed -> return FelicaBlocks(read, TransitGap.Cause.MALFORMED, null)
        }
    }
    return FelicaBlocks(read, null, null)
}

/** 一种按系统码认的 FeliCa 卡：认出它的系统码以后，怎么读下去。 */
internal interface FelicaCardReader {
    val systemCode: Int

    val scheme: TransitScheme

    /** 这种卡里有旧卡不回答「请求系统码」。盲轮询时这样的排在前面。 */
    val mayIgnoreSystemCodeRequest: Boolean get() = false

    /**
     * 用这个系统的 [idm] 读完。阻塞调用；通信断了不抛异常，按读到多少记在结果里。
     * [outOfTime] 在开始读新的一部分之前看。返回 [TransitResult.Success]、[TransitResult.Lost] 或 [TransitResult.Failed]。
     */
    fun read(felica: FelicaTransport, idm: ByteArray, outOfTime: () -> Boolean = { false }): TransitResult
}

private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF
