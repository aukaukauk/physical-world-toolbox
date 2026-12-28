package dev.toolbox.feature.lightcode

import dev.toolbox.core.camera.CameraFrame
import java.util.Locale

/**
 * 接收跟不跟得上：相机实际每秒给几帧、读出几帧、读一帧要多久，每隔 [WINDOW_NANOS] 汇成一行。
 * 只写进日志，不进界面。只在相机分析线程上用。
 */
internal class ReceivePace {
    private var start = 0L
    private var frames = 0
    private var total = 0L
    private var worst = 0L
    private val stages = IntArray(DotCodeStage.entries.size)

    /** 记一帧；攒够一段时间时返回这一段的汇总，否则返回 null。时间按画面自己的时间戳算。 */
    fun add(frame: CameraFrame, stage: DotCodeStage, costNanos: Long): String? {
        val now = frame.timestampNanos
        if (frames == 0) start = now
        frames++
        stages[stage.ordinal]++
        total += costNanos
        worst = maxOf(worst, costNanos)
        val span = now - start
        if (span < WINDOW_NANOS) return null
        val md = frame.metadata
        val line = String.format(
            Locale.ROOT,
            "%.1f fps, read %d/%d (%s), %.1f ms avg %.1f max, exposure %.1f ms, readout %.1f ms",
            (frames - 1) * 1e9 / span, stages[DotCodeStage.READ.ordinal], frames,
            DotCodeStage.entries.joinToString { "${it.name} ${stages[it.ordinal]}" },
            total / 1e6 / frames, worst / 1e6,
            (md?.exposureTimeNanos ?: 0) / 1e6, (md?.rollingShutterSkewNanos ?: 0) / 1e6,
        )
        frames = 0
        total = 0
        worst = 0
        stages.fill(0)
        return line
    }

    private companion object {
        const val WINDOW_NANOS = 2_000_000_000L
    }
}
