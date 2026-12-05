package dev.toolbox.feature.armeasure

/** 相机画面的 GL 线程（GLSurfaceView）要处在哪种状态。 */
internal enum class GlRun {
    /** 连续画：会话在跑。 */
    RUNNING,

    /** GL 线程活着但不再画：页面开始离开时用。只改渲染模式，主线程不用等 GL 线程。 */
    IDLE,

    /** `GLSurfaceView.onPause`：退后台、会话没在跑时用。主线程要等 GL 线程停下。 */
    PAUSED,
}

/** 切换要对 GLSurfaceView 做的事：[continuous] 为 null 时不改渲染模式。[result] 是切完以后的状态。 */
internal data class GlSwitch(
    val result: GlRun,
    val resume: Boolean = false,
    val pause: Boolean = false,
    val continuous: Boolean? = null,
)

/**
 * GL 线程从 [from] 切到 [to]（纯函数，有单元测试）。[from] 为 null 表示刚建好的 GLSurfaceView（GL 线程已经在跑、连续画）。
 *
 * - 开始离开（RUNNING → IDLE）只把渲染模式改成按需：`setRenderMode` 只是改个标志，不等 GL 线程。
 *   不调 `onPause`：它要在主线程上等 GL 线程画完手上这一帧，而会话的 `update` 会阻塞到下一帧相机图像，
 *   收起转场一开始就要卡上一两帧。会话本身由 ViewModel 在会话线程上暂停，GL 线程不画就不再碰它。
 * - 本来就没在画的（已经暂停、刚建好）不因为离开而开始画。
 * - 离开被打断（IDLE → RUNNING）改回连续画；退后台（→ PAUSED）照常 `onPause`，这时 GL 线程已经不画了，等得很短。
 */
internal fun glSwitch(from: GlRun?, to: GlRun): GlSwitch = when (to) {
    GlRun.RUNNING -> when (from) {
        GlRun.RUNNING -> GlSwitch(GlRun.RUNNING)
        GlRun.IDLE -> GlSwitch(GlRun.RUNNING, continuous = true)
        GlRun.PAUSED, null -> GlSwitch(GlRun.RUNNING, resume = true, continuous = true)
    }
    GlRun.IDLE -> when (from) {
        GlRun.RUNNING -> GlSwitch(GlRun.IDLE, continuous = false)
        GlRun.IDLE -> GlSwitch(GlRun.IDLE)
        GlRun.PAUSED -> GlSwitch(GlRun.PAUSED)
        null -> GlSwitch(GlRun.PAUSED, pause = true)
    }
    GlRun.PAUSED -> if (from == GlRun.PAUSED) GlSwitch(GlRun.PAUSED) else GlSwitch(GlRun.PAUSED, pause = true)
}

/**
 * 页面现在要 GL 线程处在哪种状态。[active] 是会话该不该在跑（ARCore 可用、有权限、展开完、没在离开、在前台）。
 * 正在离开、应用还在前台时只停画（[GlRun.IDLE]），其余不在跑的情况暂停。
 */
internal fun glRunFor(active: Boolean, leaving: Boolean, hostStarted: Boolean): GlRun = when {
    active -> GlRun.RUNNING
    leaving && hostStarted -> GlRun.IDLE
    else -> GlRun.PAUSED
}
