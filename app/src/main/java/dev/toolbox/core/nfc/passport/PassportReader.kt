package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import dev.toolbox.core.nfc.transit.ApduTransport
import java.time.LocalDate

/**
 * 读一本电子护照：探 EF.CardAccess（只记芯片是否声明支持 PACE）→ 选应用 → BAC → 安全报文下依次读 DG1、SOD、DG2。
 * 每读完一个文件就通过 [PassportProgress.data] 交出到那时为止的结果，中途断了前面的仍然有效。
 *
 * 只做 BAC，不做 PACE、主动认证和芯片认证。阻塞调用，在 IO 线程上调；[onProgress] 抛出的异常（例如取消）原样往外抛。
 */
object PassportReader {
    /**
     * @param keyInput [bacKeyInput] 算出的钥匙串。
     * @param random 24 个随机字节，见 [Bac.authenticate]。
     * @param today 定出生年份的世纪用。
     */
    fun read(
        transport: ApduTransport,
        keyInput: String,
        random: ByteArray,
        today: LocalDate,
        onProgress: (PassportProgress) -> Unit,
    ): PassportResult {
        var paceAdvertised = false
        var stage = PassportStage.AUTH
        var data: PassportData? = null
        try {
            onProgress(PassportProgress(PassportStage.AUTH))
            paceAdvertised = transport.send(SELECT_CARD_ACCESS).ok
            val selected = transport.send(SELECT_APPLET)
            if (!selected.ok) return PassportResult.Failed(PassportFailure.NOT_PASSPORT, selected.sw, paceAdvertised)
            val session = Bac.authenticate(transport, keyInput, random)
            val channel = SecureChannel(transport, session)

            stage = PassportStage.DG1
            onProgress(PassportProgress(stage))
            val dg1Bytes = readLdsFile(channel, LdsFile.DG1) { done, total -> onProgress(PassportProgress(PassportStage.DG1, done, total)) }
            val dg1 = parseDg1(dg1Bytes, today) ?: throw PassportException(PassportFailure.BAD_DATA)
            data = PassportData(dg1, dg1Bytes)
            onProgress(PassportProgress(stage, data = data))

            stage = PassportStage.SOD
            onProgress(PassportProgress(stage, data = data))
            val sod = readLdsFile(channel, LdsFile.SOD) { done, total -> onProgress(PassportProgress(PassportStage.SOD, done, total, data)) }
            data = PassportData(dg1, dg1Bytes, sod = sod)
            onProgress(PassportProgress(stage, data = data))

            stage = PassportStage.DG2
            val withSod = data
            onProgress(PassportProgress(stage, data = withSod))
            val dg2 = readLdsFile(channel, LdsFile.DG2) { done, total -> onProgress(PassportProgress(PassportStage.DG2, done, total, withSod)) }
            data = PassportData(dg1, dg1Bytes, sod = sod, dg2 = dg2)
            return PassportResult.Read(data)
        } catch (_: ApduLostException) {
            return stopped(data, stage, PassportFailure.LOST, null, paceAdvertised)
        } catch (e: PassportException) {
            return stopped(data, stage, e.reason, e.sw, paceAdvertised)
        }
    }

    private fun stopped(data: PassportData?, stage: PassportStage, reason: PassportFailure, sw: Int?, paceAdvertised: Boolean): PassportResult =
        if (data != null) {
            PassportResult.Read(data, stoppedAt = stage, stopReason = reason, stopSw = sw)
        } else {
            PassportResult.Failed(reason, sw, paceAdvertised)
        }

    /** 在主文件下选 EF.CardAccess（`011C`），只看回不回 9000。 */
    private val SELECT_CARD_ACCESS = byteArrayOf(0x00, 0xA4.toByte(), 0x02, 0x0C, 0x02, 0x01, 0x1C)

    /** 选电子证件应用 `A0 00 00 02 47 10 01`，不要应答数据。 */
    private val SELECT_APPLET = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x0C, 0x07, 0xA0.toByte(), 0x00, 0x00, 0x02, 0x47, 0x10, 0x01)
}
