package dev.toolbox

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.core.AppLanguage
import dev.toolbox.core.camera.CameraReleaseQueue
import dev.toolbox.core.camera.CameraWarmup
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.input.ExternalInputTap
import dev.toolbox.core.nav.ToolboxRoot
import dev.toolbox.core.perf.JankTracking
import dev.toolbox.core.perf.RefreshBoost
import dev.toolbox.core.source.DisplayModeInfo
import dev.toolbox.core.source.choosePreferredDisplayMode
import dev.toolbox.ui.components.LocalRecordingPower
import dev.toolbox.ui.theme.Appearance
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberSystemReducedMotion

/** 唯一的 Activity，竖屏锁定（见清单）。负责套主题、放应用的根（首次启动的体检或导航图）、预热相机（[CameraWarmup]），并向系统要 120 Hz 刷新率。 */
class MainActivity : ComponentActivity() {

    private var displayListener: DisplayManager.DisplayListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 换语言会重建页面，这时先于界面更新代码里的那份文字
        AppLanguage.english = resources.getBoolean(R.bool.language_english)
        enableEdgeToEdge()
        val container = (application as ToolboxApp).container
        setContent {
            val preferences by container.settings.preferences.collectAsStateWithLifecycle()
            ToolboxTheme(
                // 系统里关了动画，或者设置里打开了「减少动画」
                reducedMotion = rememberSystemReducedMotion() || preferences.reducedMotion,
                appearance = Appearance(
                    haptics = preferences.haptics,
                    highContrast = preferences.highContrast,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ToolboxTheme.colors.background),
                ) {
                    CompositionLocalProvider(LocalRecordingPower provides container.power) {
                        ToolboxRoot(startOnboarded = container.settings.onboarded)
                    }
                }
            }
        }
        // profile 包里按页面记录掉帧，汇总打到 logcat（标签 ToolboxJank）；别的包里什么也不做
        JankTracking.install(this)
        // 离开相机工具时延后的相机释放，在退到后台、锁屏时立即做完
        CameraReleaseQueue.install(this)
        requestPreferredDisplayMode()
        watchDisplayChanges()
        RefreshBoost.install(this)
        // 首页第一帧之后，在后台线程把 CameraX 和闪光灯信息准备好（打开相机类工具时不用再等）
        val hardware = container.hardware
        CameraWarmup.start(this, hasCamera = hardware.has(Hardware.CAMERA), hasFlash = hardware.has(Hardware.FLASH))
    }

    // 外接手柄、键盘的事件先给开着的测试页（见 ExternalInputTap）；没有页面要时照常分发。
    // dispatchKeyEvent 是 Activity 的公开方法，只是 androidx.core 的 ComponentActivity 把自己的覆盖标成了库内限定，
    // lint 因此误报；覆盖它并调 super 是正常用法
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        ExternalInputTap.dispatchKey(event) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        ExternalInputTap.dispatchMotion(event) || super.dispatchGenericMotionEvent(event)

    // 相机开着时，手一碰屏幕就先把刷新率要上来，跟着的动画才赶得上（见 RefreshBoost）
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> RefreshBoost.touch()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onDestroy() {
        displayListener?.let { getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(it) }
        displayListener = null
        super.onDestroy()
    }

    /**
     * 刷新率：有些系统不给没表态的应用开高刷，这里在当前分辨率下申请不超过 120 Hz 的最高档
     * （规则见 [choosePreferredDisplayMode]；屏幕已经在 120 Hz 或更高时什么也不做）。
     *
     * 这只是一个偏好：省电模式、过热降频、用户在设置里限的最高刷新率在系统里优先级都比应用的申请高，照样生效。
     */
    private fun requestPreferredDisplayMode() {
        val display = ContextCompat.getDisplayOrDefault(this)
        val target = choosePreferredDisplayMode(display.supportedModes.map { it.info() }, display.mode.info()) ?: return
        val attributes = window.attributes
        if (attributes.preferredDisplayModeId == target.id) return
        attributes.preferredDisplayModeId = target.id
        window.attributes = attributes
    }

    /**
     * 已经申请过时，屏幕换了分辨率（用户在设置里改的）就按新分辨率重选，免得一直拿着旧分辨率的模式。
     * 没申请过就不跟：刷新率变化（例如画面静止时系统降到 60 Hz）也会触发这个回调，不能因此再去申请高刷。
     */
    private fun watchDisplayChanges() {
        val manager = getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (window.attributes.preferredDisplayModeId == 0) return
                val display = ContextCompat.getDisplayOrDefault(this@MainActivity)
                if (display.displayId != displayId) return
                val requested = display.supportedModes.firstOrNull { it.modeId == window.attributes.preferredDisplayModeId }
                val current = display.mode
                val sameSize = requested != null &&
                    requested.physicalWidth == current.physicalWidth && requested.physicalHeight == current.physicalHeight
                if (sameSize) return
                window.attributes = window.attributes.also { it.preferredDisplayModeId = 0 }
                requestPreferredDisplayMode()
            }
        }
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        displayListener = listener
    }
}

private fun Display.Mode.info() = DisplayModeInfo(modeId, physicalWidth, physicalHeight, refreshRate)
