package dev.toolbox.core.camera

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.graphics.nativeCanvas
import dev.toolbox.ui.components.LivePicture

/**
 * 装着相机画面 [content] 的一层，让相机每来一帧只重画画面这一块。给 `AndroidView` 用。
 *
 * 画面控件直接放进 Compose 页面的话，它一有新画面就层层往上报「里面有东西变了」，报到页面那个 View（[root]）整块失效，
 * 整个窗口每秒跟着重画几十遍。这里把话截住：画面录在自己的一块（[LivePicture]）里，变了只重录它，页面不失效。
 * 画面控件显示、隐藏、换大小时系统会让这一层自己重画，走的还是原来的路。
 *
 * 滚到屏幕外面时照样每帧画：画面控件不画就不取走新的一帧，相机的缓冲会被占满。
 */
@SuppressLint("ViewConstructor")
internal class LiveViewHost<V : View>(val content: V, private val root: View) : FrameLayout(content.context) {
    private val picture = LivePicture { drawContent(it.nativeCanvas) }

    init {
        content.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        picture.attach(root)
    }

    override fun onDetachedFromWindow() {
        picture.detach(discard = true)
        super.onDetachedFromWindow()
    }

    // 不往上报：上面那层一听到就会让整个页面失效
    @SuppressLint("MissingSuperCall")
    override fun onDescendantInvalidated(child: View, target: View) = picture.invalidate()

    override fun dispatchDraw(canvas: Canvas) {
        // 软件画布不认 RenderNode，照普通的画
        if (!canvas.isHardwareAccelerated) return super.dispatchDraw(canvas)
        // 走到这里是这一层自己要重画（画面控件显示、隐藏、换大小），里面的也要重录
        picture.invalidate()
        picture.setBounds(0, 0, width, height)
        picture.drawTo(canvas)
    }

    private fun drawContent(canvas: Canvas) = super.dispatchDraw(canvas)
}
