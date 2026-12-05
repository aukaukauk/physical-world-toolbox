package dev.toolbox.core.input

import android.view.KeyEvent
import android.view.MotionEvent

/**
 * 外接手柄、键盘的事件转发点（进程内单例，只在主线程用）。
 *
 * [dev.toolbox.MainActivity] 的 `dispatchKeyEvent` / `dispatchGenericMotionEvent` 先问这里，没人要再照常分发。
 * 手柄摇杆的 `MotionEvent` 在 Compose 里没有公开的接法，走 Activity 不依赖哪个控件有焦点。
 *
 * 同一时刻只有一个监听者（开着的那一页）。没有监听者时两个 dispatch 都返回 false，Activity 的行为和没有这个类时一样。
 * 监听者不要保存传进来的事件对象：系统会回收重用，要当场把数取出来。
 */
object ExternalInputTap {

    interface Listener {
        /** 返回 true 表示吃掉这个事件：不再往下分发，系统也不补返回键（手柄 B 键、键盘 Esc 的后备动作）。 */
        fun onKey(event: KeyEvent): Boolean

        /** 返回 true 表示吃掉这个事件。 */
        fun onMotion(event: MotionEvent): Boolean
    }

    private var listener: Listener? = null

    fun attach(listener: Listener) {
        this.listener = listener
    }

    /** 只在当前的监听者还是 [listener] 时清空：新页面先挂上、旧页面后摘下时不会把新的摘掉。 */
    fun detach(listener: Listener) {
        if (this.listener === listener) this.listener = null
    }

    fun dispatchKey(event: KeyEvent): Boolean = listener?.onKey(event) ?: false

    fun dispatchMotion(event: MotionEvent): Boolean = listener?.onMotion(event) ?: false
}
