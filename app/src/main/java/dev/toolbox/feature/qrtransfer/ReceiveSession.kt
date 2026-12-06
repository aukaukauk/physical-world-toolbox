package dev.toolbox.feature.qrtransfer

/** 接收的阶段。 */
enum class ReceivePhase {
    /** 还没收到本工具的帧。 */
    WAITING,

    /** 收到了，秩还没到 k。 */
    RECEIVING,

    /** 秩到了 k，正在回代、验校验。 */
    SOLVING,

    /** 收完、校验通过。 */
    DONE,

    /** 收完但校验没通过。 */
    FAILED,
    ;

    val finished: Boolean get() = this == DONE || this == FAILED
}

/**
 * 接收进度的快照（纯数据，页面直接用）。
 *
 * @property rank 已经收到的线性无关帧数；到 [k] 就能还原。
 * @property useful / duplicate / foreign 有用的帧、重复的帧、别的传输（会话对不上）的帧。
 * @property bytesPerSecond 最近 [ReceiveSession.RATE_WINDOW_NANOS] 内有用帧折算的速率；没有时为 null。
 * @property remainingSeconds 按这个速率还要多久；没有速率时为 null。
 * @property switched 途中对面重新开始了播放或换了内容（两者分不出），已经改跟新的那一次。
 * @property stalled 好一阵没认出本工具的码（见 [ReceiveSession.STALL_NANOS]）。
 * @property content 收完的内容（只在 [ReceivePhase.DONE] 时有）。
 */
data class ReceiveProgress(
    val phase: ReceivePhase = ReceivePhase.WAITING,
    val rank: Int = 0,
    val k: Int = 0,
    val blockSize: Int = 0,
    val streamLen: Int = 0,
    val useful: Int = 0,
    val duplicate: Int = 0,
    val foreign: Int = 0,
    val bytesPerSecond: Double? = null,
    val remainingSeconds: Double? = null,
    val switched: Boolean = false,
    val stalled: Boolean = false,
    val content: TransferContent? = null,
) {
    /** 0–100；还不知道 k 时为 null。 */
    val percent: Int? get() = if (k > 0) rank * 100 / k else null

    /** 收到过任何一帧（包括别的传输），「重新接收」才有意义。 */
    val anyFrame: Boolean get() = useful + duplicate + foreign > 0
}

/**
 * 一次接收：第一帧定下跟哪一次传输；之后对不上的帧记成「别的传输」，但连续 [SWITCH_AFTER] 个不同的帧都是同一组新的头时
 * （对面停了重新开始、换了内容），清空重来、改跟新的那一组。同一帧被相机连读几次只算一帧，免得镜头扫过旁边
 * 另一块屏幕的一瞬间就把已收的进度丢掉。秩到 k 后由调用方调 [finish] 回代、验校验。
 *
 * 纯类，不碰 Android；只在相机分析线程上用，不是线程安全的。时间都是同一个单调时钟的纳秒。
 */
class ReceiveSession {
    private var header: TransferHeader? = null
    private var decoder: FountainDecoder? = null
    private var lastSeq: Long = -1

    private var candidate: TransferHeader? = null
    private val pending = ArrayList<TransferFrame>(SWITCH_AFTER)

    private val usefulTimes = ArrayDeque<Long>()
    private var lastSeenNanos: Long? = null
    private var lastCallNanos: Long? = null

    private var progress = ReceiveProgress()

    val current: ReceiveProgress get() = progress

    /** 这一帧没认出本工具的码（或根本没有码）。只更新「好一阵没认出」。 */
    fun tick(nowNanos: Long): ReceiveProgress {
        touch(nowNanos)
        return publish(nowNanos)
    }

    /** 认出一帧。 */
    fun offer(frame: TransferFrame, nowNanos: Long): ReceiveProgress {
        touch(nowNanos)
        lastSeenNanos = nowNanos
        if (progress.phase.finished || progress.phase == ReceivePhase.SOLVING) return publish(nowNanos)
        val current = header
        if (current == null) {
            start(frame.header, switched = false)
        } else if (frame.header != current) {
            progress = progress.copy(foreign = progress.foreign + 1)
            if (frame.header == candidate) {
                if (pending.none { it.seq == frame.seq }) pending += frame
            } else {
                candidate = frame.header
                pending.clear()
                pending += frame
            }
            if (pending.size < SWITCH_AFTER) return publish(nowNanos)
            val replay = pending.toList()
            start(frame.header, switched = true)
            replay.forEach { feed(it, nowNanos) }
            return publish(nowNanos)
        } else {
            candidate = null
            pending.clear()
        }
        feed(frame, nowNanos)
        return publish(nowNanos)
    }

    /**
     * 阶段是 [ReceivePhase.SOLVING] 时调用：回代、拆容器、验校验，得到 [ReceivePhase.DONE] 或 [ReceivePhase.FAILED]。
     * 其他阶段什么也不做。k 大时要零点几秒，调用方先把 SOLVING 发给页面再调它。
     */
    fun finish(nowNanos: Long): ReceiveProgress {
        val d = decoder
        if (progress.phase != ReceivePhase.SOLVING || d == null) return publish(nowNanos)
        val content = TransferContainer.unpack(d.solve(progress.streamLen))
        progress = if (content != null) {
            progress.copy(phase = ReceivePhase.DONE, content = content)
        } else {
            progress.copy(phase = ReceivePhase.FAILED)
        }
        decoder = null
        return publish(nowNanos)
    }

    private fun start(h: TransferHeader, switched: Boolean) {
        header = h
        decoder = FountainDecoder(h.k, h.blockSize, h.sessionId)
        lastSeq = -1
        candidate = null
        pending.clear()
        usefulTimes.clear()
        progress = progress.copy(
            phase = ReceivePhase.RECEIVING,
            rank = 0,
            k = h.k,
            blockSize = h.blockSize,
            streamLen = h.streamLen,
            useful = 0,
            duplicate = 0,
            // 改跟新的一组时，之前记成「别的传输」的就是现在这一次，不再算
            foreign = 0,
            switched = progress.switched || switched,
        )
    }

    private fun feed(frame: TransferFrame, nowNanos: Long) {
        val d = decoder ?: return
        if (frame.seq == lastSeq) {
            // 相机一秒拍的帧比屏幕换的多，同一个码常被连读好几次
            progress = progress.copy(duplicate = progress.duplicate + 1)
            return
        }
        lastSeq = frame.seq
        when (d.offer(frame.seq, frame.payload)) {
            FountainOffer.USEFUL -> {
                usefulTimes.addLast(nowNanos)
                progress = progress.copy(
                    rank = d.rank,
                    useful = progress.useful + 1,
                    phase = if (d.complete) ReceivePhase.SOLVING else ReceivePhase.RECEIVING,
                )
            }
            FountainOffer.DUPLICATE -> progress = progress.copy(duplicate = progress.duplicate + 1)
        }
    }

    /** 两次调用隔得太久（相机关过：退后台、切到发送）时，从现在重新计「好一阵没认出」。 */
    private fun touch(nowNanos: Long) {
        val last = lastCallNanos
        if (last == null || nowNanos - last > RESUME_GAP_NANOS) lastSeenNanos = nowNanos
        lastCallNanos = nowNanos
    }

    private fun publish(nowNanos: Long): ReceiveProgress {
        while (usefulTimes.isNotEmpty() && nowNanos - usefulTimes.first() >= RATE_WINDOW_NANOS) usefulTimes.removeFirst()
        val active = progress.phase == ReceivePhase.RECEIVING
        val perSecond = usefulTimes.size / (RATE_WINDOW_NANOS / 1e9)
        val rate = if (active && usefulTimes.isNotEmpty()) perSecond * progress.blockSize else null
        val remaining = if (rate != null) (progress.k - progress.rank) / perSecond else null
        val seen = lastSeenNanos
        val stalled = !progress.phase.finished && progress.phase != ReceivePhase.SOLVING &&
            seen != null && nowNanos - seen >= STALL_NANOS
        progress = progress.copy(bytesPerSecond = rate, remainingSeconds = remaining, stalled = stalled)
        return progress
    }

    companion object {
        /** 连续几个不同的帧都是同一组新的头，就改跟新的。 */
        const val SWITCH_AFTER = 3

        /** 速率按最近这么长时间里的有用帧算。 */
        const val RATE_WINDOW_NANOS = 3_000_000_000L

        /** 这么久没认出本工具的码，就提示靠近、换小密度。 */
        const val STALL_NANOS = 5_000_000_000L

        /** 两次调用隔这么久，当作相机关过又开了。 */
        const val RESUME_GAP_NANOS = 1_000_000_000L
    }
}
