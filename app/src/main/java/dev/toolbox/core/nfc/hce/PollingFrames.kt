package dev.toolbox.core.nfc.hce

import android.nfc.cardemulation.PollingFrame
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * 把系统的轮询帧转成 [PollFrame]。单独放一个对象：低版本系统加载服务类时不会碰到 `PollingFrame` 这个类。
 */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
internal object PollingFrames {
    fun convert(frames: List<PollingFrame>): List<PollFrame> = frames.map { frame ->
        PollFrame(
            type = frame.type.toChar(),
            data = frame.data,
            timestampMicros = frame.timestamp,
            gain = frame.vendorSpecificGain,
        )
    }
}
