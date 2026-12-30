package dev.toolbox.feature.sky

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 图上的卫星一颗颗淡入、淡出：刚收到的淡进来，收不到了的留在原处淡掉。打开页面时就有的直接在。 */
@Composable
internal fun rememberSatelliteFades(satellites: State<List<Satellite>>): SatelliteFades {
    val scope = rememberCoroutineScope()
    val spec = ToolboxTheme.motion.itemFade()
    val fades = remember(satellites) { SatelliteFades(scope, Snapshot.withoutReadObservation { satellites.value }) }
    LaunchedEffect(fades, spec) { snapshotFlow { satellites.value }.collect { fades.update(it, spec) } }
    return fades
}

/** 见 [rememberSatelliteFades]。只在主线程用，在绘制阶段读。 */
@Stable
internal class SatelliteFades(private val scope: CoroutineScope, first: List<Satellite>) {

    /** 要画的：现在收得到的，加上还没淡完的。弱的在前。 */
    var shown: List<Satellite> by mutableStateOf(first)
        private set

    private val alphas = HashMap<Any, Animatable<Float, AnimationVector1D>>()

    fun alpha(satellite: Satellite): Float = alphas[keyOf(satellite)]?.value ?: 1f

    fun update(now: List<Satellite>, spec: FiniteAnimationSpec<Float>) {
        val before = shown.associateBy(::keyOf)
        val keys = now.mapTo(HashSet(), ::keyOf)
        for (key in keys) {
            val alpha = alphas[key]
            if (key !in before) {
                fade(key, Animatable(0f).also { alphas[key] = it }, 1f, spec)
            } else if (alpha != null && alpha.targetValue != 1f) {
                // 淡到一半又收到了，从现在的样子淡回来
                fade(key, alpha, 1f, spec)
            }
        }
        val leaving = before.filterKeys { it !in keys }
        for (key in leaving.keys) {
            val alpha = alphas.getOrPut(key) { Animatable(1f) }
            if (alpha.targetValue != 0f) fade(key, alpha, 0f, spec)
        }
        shown = if (leaving.isEmpty()) now else (now + leaving.values).sortedBy { it.cn0DbHz }
    }

    private fun fade(key: Any, alpha: Animatable<Float, AnimationVector1D>, to: Float, spec: FiniteAnimationSpec<Float>) {
        scope.launch {
            alpha.animateTo(to, spec)
            if (to == 0f) {
                shown = shown.filter { keyOf(it) != key }
                alphas.remove(key)
            }
        }
    }

    private companion object {
        /** 同一颗卫星的两个频段是两条，分开算。 */
        fun keyOf(satellite: Satellite): Any = Triple(satellite.constellationType, satellite.svid, satellite.carrierFrequencyHz)
    }
}
