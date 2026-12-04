package dev.toolbox.feature.armeasure

/**
 * AR 测量的界面状态（纯数据，预览里直接构造）。读数是格式化好的文字：GL 线程每帧都发快照，
 * 数字没变（四舍五入以后）时状态相等，界面不重组。点和线的位置不在这里，由取景框上的画布在绘制阶段读快照。
 */
data class ArMeasureUiState(
    val availability: ArAvailability = ArAvailability.Checking,
    val session: ArSessionStatus = ArSessionStatus.Idle,
    val mode: MeasureMode = MeasureMode.DISTANCE,
    val guide: ArGuide = ArGuide.STARTING,
    val tracking: Boolean = false,
    val planesDetected: Boolean = false,
    val pointCount: Int = 0,
    val canAdd: Boolean = false,
    /**
     * 「撤销」「清空」能不能点：会话在跑、这次恢复后已经有画面。命令要等下一帧相机画面才执行，
     * 会话停着时点了会攒起来，恢复后一次删掉好几个点。
     */
    val canEditPoints: Boolean = false,
    /** 主读数（取景框上方）：距离 / 高度差 / 面积。 */
    val headline: MeasureText? = null,
    /** 读数卡里的概括：总长 / 最大高差 / 周长。 */
    val summary: MeasureText? = null,
    /** 准星命中的面；没命中为 null。 */
    val surface: HitSurface? = null,
) {
    companion object {
        /** @param streaming 这次恢复会话以后已经有相机画面了（[ArSessionController.streaming]）。 */
        fun from(
            availability: ArAvailability,
            session: ArSessionStatus,
            mode: MeasureMode,
            snapshot: ArFrameSnapshot?,
            streaming: Boolean,
        ): ArMeasureUiState {
            // 会话没在跑、或刚恢复还没有新画面时，上一份快照只用来保留已经量出的数（锚点还在会话里），不能拿来加点
            val live = snapshot.takeIf { session is ArSessionStatus.Running && streaming }
            val tracking = live?.tracking == ArTracking.TRACKING
            val points = snapshot?.points.orEmpty()
            val hit = live?.hit?.takeIf { tracking }
            val result = Measure.result(mode, points, hit?.position)
            return ArMeasureUiState(
                availability = availability,
                session = session,
                mode = mode,
                guide = if (live != null) ArGuides.select(live) else ArGuide.STARTING,
                tracking = tracking,
                planesDetected = live?.planesDetected == true,
                pointCount = points.size,
                canAdd = ArGuides.canAddPoint(live),
                canEditPoints = live != null,
                headline = MeasureFormat.headline(mode, result.headline),
                summary = MeasureFormat.length(result.summary),
                surface = hit?.surface,
            )
        }
    }
}
