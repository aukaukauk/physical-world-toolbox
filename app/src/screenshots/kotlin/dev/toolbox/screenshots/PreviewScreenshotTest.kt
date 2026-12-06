@file:OptIn(ExperimentalRoborazziApi::class)

package dev.toolbox.screenshots

import android.app.Application
import com.github.takahirom.roborazzi.CaptureResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.RoborazziComposeSetupOption
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.background
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.inspectionMode
import com.github.takahirom.roborazzi.locale
import com.github.takahirom.roborazzi.previewDevice
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import sergio.sastre.composable.preview.scanner.android.AndroidComposablePreviewScanner
import sergio.sastre.composable.preview.scanner.android.AndroidPreviewInfo
import sergio.sastre.composable.preview.scanner.core.preview.ComposablePreview
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 把 app 里全部 @Preview 画成 PNG（docs/screenshots.md）。只有加了 `-Pscreenshots` 才编译和运行。
 *
 * 每个预览按 [ShotPlan] 画在常见手机、窄屏大字两种画布上（预览自己写了字体缩放或设备的照它画一张），
 * 图写到 `app/build/outputs/screenshots/<配置>/`，同一目录下 `report.tsv` 每张一行、`summary.txt` 是统计。
 * 要真机上的东西才画得出来的（[SkipReason]）记成跳过，别的异常照常算失败；一直在动画的预览停住画面再截
 * （[ShotRun.ANIMATION_LIMIT_SECONDS]）；没写高度的预览图和加高过的窗口一样高时单记一档（[ShotSpec.fillsTallWindow]）。
 * 不做像素比对。
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 换成空的 Application：应用自己的那个启动时要探测硬件、建全部数据源，预览用不着，每张图都建一次还慢
@Config(application = Application::class, qualifiers = PreviewScreenshotTest.BASE_QUALIFIERS)
class PreviewScreenshotTest(private val shot: PreviewShot) {

    @Test
    fun capture() {
        val started = System.nanoTime()
        val file = File(ShotRun.report.dir, shot.relativePath)
        val frozen = AtomicBoolean(false)
        val watchdog = ShotRun.watchdog.schedule(
            {
                frozen.set(true)
                ShadowChoreographer.setPaused(true)
            },
            ShotRun.ANIMATION_LIMIT_SECONDS,
            TimeUnit.SECONDS,
        )
        val result = try {
            runCatching {
                captureRoboImage(
                    file = file,
                    roborazziOptions = ShotRun.options,
                    roborazziComposeOptions = shot.composeOptions(),
                ) { shot.preview() }
            }
        } finally {
            watchdog.cancel(false)
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        val error = result.exceptionOrNull()
        val name = shot.preview.previewInfo.name
        if (error == null) {
            val outcome = when {
                shot.spec.tallWindow && shot.spec.fillsTallWindow(ShotReport.pngHeight(file)) -> ShotReport.Outcome.FILLS_WINDOW
                frozen.get() -> ShotReport.Outcome.FROZEN
                else -> ShotReport.Outcome.SAVED
            }
            ShotRun.report.record(shot.toString(), name, outcome, millis)
            return
        }
        val reason = SkipReason.of(error)
        if (reason == null) {
            ShotRun.report.record(shot.toString(), name, ShotReport.Outcome.FAILED, millis, error = error)
            throw error
        }
        ShotRun.report.record(shot.toString(), name, ShotReport.Outcome.SKIPPED, millis, reason.label, error)
        throw AssumptionViolatedException(reason.label, error)
    }

    companion object {
        /**
         * 简体中文、xhdpi（每 dp 2 像素，[ShotPlan.PX_PER_DP]），常见手机一屏大小。窗口的宽高每张图都会覆盖：
         * 写了高度的用写的，写了设备的用设备的屏幕，都没写的把窗口加高（[ShotSpec.tallWindow]）。
         */
        const val BASE_QUALIFIERS = "zh-rCN-w${ShotPlan.PHONE_WIDTH_DP}dp-h${ShotPlan.SCREEN_HEIGHT_DP}dp-xhdpi"

        /** Robolectric 在自己的类加载器里会再取一次参数、按下标对应，所以必须每次顺序一样：[PreviewShots] 排好了序。 */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shots(): List<PreviewShot> = PreviewShots.all
    }
}

/** 一张截图：哪个预览、叫什么、画在什么画布上。 */
class PreviewShot(
    val preview: ComposablePreview<AndroidPreviewInfo>,
    val id: ShotId,
    val spec: ShotSpec,
) {
    val relativePath: String get() = "${spec.config.dirName}/${id.relativePath}"

    fun composeOptions(): RoborazziComposeOptions {
        val info = preview.previewInfo
        return RoborazziComposeOptions {
            if (spec.device.isNotBlank()) previewDevice(spec.device)
            size(widthDp = spec.widthDp, heightDp = spec.heightDp)
            // 只把窗口加高，不给内容定高：ComposeView 是 WRAP_CONTENT，图按内容的自然高度出
            if (spec.tallWindow) addOption(WindowHeight(ShotPlan.TALL_WINDOW_DP))
            background(showBackground = info.showBackground, backgroundColor = info.backgroundColor)
            if (info.locale.isNotBlank()) locale(info.locale)
            uiMode(info.uiMode)
            fontScale(spec.fontScale)
            // 和 Android Studio 画预览时一样，LocalInspectionMode 为 true
            inspectionMode(true)
        }
    }

    override fun toString(): String = "${spec.config.dirName}:${id.dotted}"
}

/**
 * 只改 Robolectric 窗口的高度：加一个 `h…dp` 限定符，排在 [BASE_QUALIFIERS][PreviewScreenshotTest.BASE_QUALIFIERS]
 * 和 `size` 给的宽度、方向之后生效。截完 Roborazzi 会把限定符恢复原样。
 */
private class WindowHeight(private val heightDp: Int) : RoborazziComposeSetupOption {
    override fun configure(configBuilder: RoborazziComposeSetupOption.ConfigBuilder) {
        configBuilder.addRobolectricQualifier("h${heightDp}dp")
    }
}

internal object PreviewShots {

    val all: List<PreviewShot> by lazy { scan(ShotFilter.parse(System.getProperty("toolbox.screenshots.filter"))) }

    private fun scan(filter: ShotFilter): List<PreviewShot> {
        val previews = AndroidComposablePreviewScanner()
            .scanPackageTrees(ShotId.ROOT_PACKAGE)
            .includePrivatePreviews()
            .getPreviews()
        val planned = previews.flatMap { preview ->
            val id = ShotId.of(preview.declaringClass, preview.methodName)
            if (!filter.matches(id.dotted)) return@flatMap emptyList()
            val info = preview.previewInfo
            ShotPlan.specs(PreviewCanvas(info.widthDp, info.heightDp, info.fontScale, info.device))
                .map { PreviewShot(preview, id, it) }
        }
        // 一个函数上叠了几个 @Preview、又落到同一种配置时才加序号（按扫描到的顺序），平常文件名里没有序号
        val sameName = planned.groupBy { it.toString() }
        return planned.map { shot ->
            val group = sameName.getValue(shot.toString())
            if (group.size == 1) return@map shot
            val index = group.indexOfFirst { it === shot } + 1
            PreviewShot(shot.preview, ShotId.of(shot.preview.declaringClass, shot.preview.methodName, index), shot.spec)
        }.sortedBy { it.toString() }
    }
}

internal object ShotRun {

    /**
     * 一直在动的预览（比如拿到焦点的输入框，光标一直闪）：Robolectric 的编舞者每要一帧就把时钟往前拨、当场出帧，
     * Roborazzi 截图前等主线程空闲就永远等不到。一张图画了这么久还没截完，就让编舞者停下、不再当场出帧，
     * 等待随即结束，截到的是那一刻的画面。正常的图几十到几百毫秒就截完，碰不到这个时限。
     * 下一张图开始时 Robolectric 会把编舞者恢复原样。
     */
    const val ANIMATION_LIMIT_SECONDS = 10L

    val watchdog: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "screenshot-watchdog").apply { isDaemon = true }
    }

    /** 第一张图开始画时才建（会清空输出目录），只在 Robolectric 的类加载器里用到。 */
    val report: ShotReport by lazy {
        ShotReport(File(checkNotNull(System.getProperty("toolbox.screenshots.dir")) { "要用 -Pscreenshots 从 Gradle 运行" }))
    }

    /** 只存图：不比对、不写 Roborazzi 自己的 JSON 报告（结果在 [ShotReport] 里）。 */
    val options = RoborazziOptions(
        taskType = RoborazziTaskType.Record,
        reportOptions = RoborazziOptions.ReportOptions(
            captureResultReporter = object : RoborazziOptions.CaptureResultReporter {
                override fun report(captureResult: CaptureResult, roborazziTaskType: RoborazziTaskType) = Unit
            },
        ),
    )
}
