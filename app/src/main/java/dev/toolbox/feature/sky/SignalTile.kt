package dev.toolbox.feature.sky

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/**
 * 整行的一块，一个星座一根粗柱：高低和数字是这一类里最强的信号，柱里的图形就是主图的图例。
 * 点一根只看这个星座，再点一下回到全部。五根总在，卫星来去时版面不动。
 */
@Composable
internal fun SignalTile(state: State<SkyViewUiState>, only: Constellation?, onFilter: (Constellation?) -> Unit) {
    Row(Modifier.whiteTile().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (constellation in Constellation.entries) {
            val signal by rememberStructure(state, constellation) { ConstellationSignal.of(state.value.shown(constellation)) }
            ConstellationColumn(
                constellation = constellation,
                signal = signal,
                selected = only == constellation,
                dimmed = only != null && only != constellation,
                onClick = { onFilter(if (only == constellation) null else constellation) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 一个星座的柱子要写、要画的，和上一秒一样时那根柱子就不用动。[strongest] 是最强的信号，取整；一颗也没有时为 null。 */
private data class ConstellationSignal(val count: Int, val used: Int, val strongest: Int?, val level: Float) {
    companion object {
        fun of(satellites: List<Satellite>): ConstellationSignal {
            val strongest = satellites.maxOfOrNull { it.cn0DbHz }
            return ConstellationSignal(
                count = satellites.size,
                used = SkyMath.usedCount(satellites),
                strongest = strongest?.roundToInt(),
                level = strongest?.let(SkyMath::columnFraction) ?: 0f,
            )
        }
    }
}

@Composable
private fun ConstellationColumn(
    constellation: Constellation,
    signal: ConstellationSignal,
    selected: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val name = stringResource(constellationName(constellation))
    val strongest = signal.strongest
    val description = if (strongest == null) {
        stringResource(R.string.sky_constellation_none_description, name)
    } else {
        stringResource(R.string.sky_constellation_description, name, signal.count, signal.used, strongest)
    }
    val fill by animateColorAsState(if (selected) colors.inkFill else Category.POSITION.color.container, motion.controlColor(), label = "sky-column")
    // 选中的星座一颗也没有时没有柱子可以变深，换成底色变深
    val track by animateColorAsState(if (selected && strongest == null) colors.inkFill else colors.track, motion.controlColor(), label = "sky-column-track")
    val content by animateColorAsState(if (selected) colors.onInk else colors.ink, motion.controlColor(), label = "sky-column-content")
    val level = animateFloatAsState(signal.level, motion.readingSettle(), label = "sky-column-level")
    val strength = animateFloatAsState(if (dimmed) DIMMED_ALPHA else 1f, motion.stateChange(), label = "sky-column-strength")
    val shape = ToolboxTheme.shapes.row
    val square = CornerSize(0.dp)
    val top = remember(shape) { shape.copy(bottomStart = square, bottomEnd = square) }
    val bottom = remember(shape) { shape.copy(topStart = square, topEnd = square) }
    val corners = remember { SmoothCornerCovers() }
    Column(
        modifier = modifier
            .pressable(onClick = onClick)
            .semantics {
                contentDescription = description
                this.selected = selected
            }
            .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(108.dp).background(track, top).clipToBounds()) {
            // 整根柱子往下沉，露出来的就是高度；底边先是方的，最后用外面的底色盖圆
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = (1f - level.value) * size.height
                        alpha = strength.value
                    }
                    .background(fill, shape),
            ) {
                FadingReading(
                    value = strongest?.toString(),
                    unit = null,
                    style = typography.cardTitle,
                    unitStyle = typography.tag,
                    color = content,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )
            }
            Spacer(Modifier.fillMaxSize().drawBehind { corners.draw(this, bottom, colors.card) })
            Canvas(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).size(18.dp).graphicsLayer { alpha = strength.value }) {
                drawSatelliteMarker(constellation, center, 17.dp.toPx(), content)
            }
        }
        Text(
            text = name,
            style = typography.tag,
            color = colors.ink,
            maxLines = 1,
            softWrap = false,
            // 英文的 GLONASS 比柱子宽一点点，居中往两边多占，不裁
            modifier = Modifier.wrapContentWidth(unbounded = true).graphicsLayer { alpha = strength.value },
        )
    }
}

private fun constellationName(c: Constellation): Int = when (c) {
    Constellation.GPS -> R.string.sky_gps
    Constellation.BEIDOU -> R.string.sky_beidou
    Constellation.GALILEO -> R.string.sky_galileo
    Constellation.GLONASS -> R.string.sky_glonass
    Constellation.OTHER -> R.string.sky_other
}

private const val DIMMED_ALPHA = 0.4f
