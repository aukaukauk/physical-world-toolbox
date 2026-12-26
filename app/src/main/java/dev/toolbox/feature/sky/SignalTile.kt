package dev.toolbox.feature.sky

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/**
 * 整行的一块，一个星座一根粗柱：高低和数字是这一类里最强的信号，柱里的图形就是主图的图例。
 * 点一根只看这个星座，再点一下回到全部。五根总在，卫星来去时版面不动。
 */
@Composable
internal fun SignalTile(state: SkyViewUiState, only: Constellation?, onFilter: (Constellation?) -> Unit) {
    Row(Modifier.whiteTile().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (constellation in Constellation.entries) {
            ConstellationColumn(
                constellation = constellation,
                satellites = state.shown(constellation),
                selected = only == constellation,
                dimmed = only != null && only != constellation,
                onClick = { onFilter(if (only == constellation) null else constellation) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ConstellationColumn(
    constellation: Constellation,
    satellites: List<Satellite>,
    selected: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val name = stringResource(constellationName(constellation))
    val strongest = satellites.maxOfOrNull { it.cn0DbHz }
    val description = if (strongest == null) {
        stringResource(R.string.sky_constellation_none_description, name)
    } else {
        stringResource(R.string.sky_constellation_description, name, satellites.size, SkyMath.usedCount(satellites), strongest.roundToInt())
    }
    val fill by animateColorAsState(if (selected) colors.inkFill else Category.POSITION.color.container, motion.controlColor(), label = "sky-column")
    // 选中的星座一颗也没有时没有柱子可以变深，换成底色变深
    val track by animateColorAsState(if (selected && strongest == null) colors.inkFill else colors.track, motion.controlColor(), label = "sky-column-track")
    val content by animateColorAsState(if (selected) colors.onInk else colors.ink, motion.controlColor(), label = "sky-column-content")
    val level = animateFloatAsState(strongest?.let(SkyMath::columnFraction) ?: 0f, motion.readingSettle(), label = "sky-column-level")
    val strength = animateFloatAsState(if (dimmed) DIMMED_ALPHA else 1f, motion.stateChange(), label = "sky-column-strength")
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
        Box(Modifier.fillMaxWidth().height(108.dp).clip(ToolboxTheme.shapes.row).background(track)) {
            // 整根柱子往下沉，露出来的就是高度；底边的圆角由外面的底色裁出
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = (1f - level.value) * size.height
                        alpha = strength.value
                    }
                    .clip(ToolboxTheme.shapes.row)
                    .background(fill),
            ) {
                FadingReading(
                    value = strongest?.roundToInt()?.toString(),
                    unit = null,
                    style = typography.cardTitle,
                    unitStyle = typography.tag,
                    color = content,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )
            }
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
            modifier = Modifier.graphicsLayer { alpha = strength.value },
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
