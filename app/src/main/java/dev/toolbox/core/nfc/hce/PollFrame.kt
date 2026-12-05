package dev.toolbox.core.nfc.hce

/**
 * 观察模式下收到的一个轮询帧（系统 `PollingFrame` 的纯数据副本，单元测试里可以直接造）。
 *
 * @param type 帧的种类：`'A'`、`'B'`、`'F'` 是三类卡的寻卡帧，`'O'` 是场打开，`'X'` 是场关闭，`'U'` 是芯片认不出的帧。
 * @param data 帧的原始字节（不含校验）；场开关帧通常是空的。
 * @param timestampMicros 芯片给的时间戳，单位微秒。起点不定，只能帧与帧相减。
 * @param gain 芯片厂商自定的场强相对值（0–255）；芯片不报时为 −1。
 */
class PollFrame(val type: Char, val data: ByteArray, val timestampMicros: Long, val gain: Int) {
    companion object {
        const val TYPE_A = 'A'
        const val TYPE_B = 'B'
        const val TYPE_F = 'F'
        const val FIELD_ON = 'O'
        const val FIELD_OFF = 'X'
        const val UNKNOWN = 'U'
    }
}

/** 系统一次交给服务的一批帧，[arrivalNanos] 是到达时刻（`SystemClock.elapsedRealtimeNanos()` 基准）。 */
class FrameBatch(val frames: List<PollFrame>, val arrivalNanos: Long)
