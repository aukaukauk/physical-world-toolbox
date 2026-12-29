package dev.toolbox.ui.components

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription

/**
 * 给一直在变的读数、图形配的整句，用法同 `clearAndSetSemantics { contentDescription = text() }`。
 *
 * 整句要查字符串资源、格式化数字。放在普通的语义块里，读数每秒变几十次就跟着拼几十次，而没开读屏时没有人听。
 * 这里没开读屏时只拼第一次；开着时每秒更新一次，听到的最多是一秒前的。
 *
 * @param clear 下面的内容都由这一句代替；false 时同 `semantics(mergeDescendants = true)`，和下面的内容合在一起念。
 */
fun Modifier.spoken(clear: Boolean = true, text: () -> String): Modifier = this then SpokenElement(clear, text)

private class SpokenElement(private val clear: Boolean, private val text: () -> String) : ModifierNodeElement<SpokenNode>() {
    override fun create() = SpokenNode(clear, text)

    override fun update(node: SpokenNode) = node.update(clear, text)

    override fun InspectorInfo.inspectableProperties() {
        name = "spoken"
        properties["clear"] = clear
    }

    override fun equals(other: Any?) = other is SpokenElement && other.clear == clear && other.text === text

    override fun hashCode() = text.hashCode() * 31 + clear.hashCode()
}

private class SpokenNode(private var clear: Boolean, private var text: () -> String) : Modifier.Node(), SemanticsModifierNode {
    override val shouldAutoInvalidate: Boolean get() = false
    override val shouldClearDescendantSemantics: Boolean get() = clear
    override val shouldMergeDescendantSemantics: Boolean get() = !clear

    override fun onAttach() = SpokenBeat.join(requireView().context)

    override fun onDetach() = SpokenBeat.leave()

    fun update(clear: Boolean, text: () -> String) {
        this.clear = clear
        this.text = text
        invalidateSemantics()
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        SpokenBeat.follow()
        contentDescription = Snapshot.withoutReadObservation(text)
    }
}

/** 开着读屏（或别的无障碍服务）时每秒跳一下，[spoken] 跟着它重新拼。整个应用一份，只在主线程用。 */
private object SpokenBeat {
    private val beat = mutableIntStateOf(0)
    private val main = Handler(Looper.getMainLooper())
    private var manager: AccessibilityManager? = null
    private var users = 0

    private val tick = object : Runnable {
        override fun run() {
            beat.intValue++
            if (users > 0 && manager?.isEnabled == true) main.postDelayed(this, PERIOD_MILLIS)
        }
    }

    private val onSwitched = AccessibilityManager.AccessibilityStateChangeListener { restart() }

    /** 在拼整句的地方读一下，跳的时候就会重新拼。 */
    fun follow() {
        beat.intValue
    }

    fun join(context: Context) {
        if (users++ > 0) return
        val service = context.applicationContext.getSystemService(AccessibilityManager::class.java)
        manager = service
        service?.addAccessibilityStateChangeListener(onSwitched, main)
        if (service?.isEnabled == true) main.postDelayed(tick, PERIOD_MILLIS)
    }

    fun leave() {
        if (--users > 0) return
        main.removeCallbacks(tick)
        manager?.removeAccessibilityStateChangeListener(onSwitched)
        manager = null
    }

    private fun restart() {
        main.removeCallbacks(tick)
        tick.run()
    }

    private const val PERIOD_MILLIS = 1_000L
}
