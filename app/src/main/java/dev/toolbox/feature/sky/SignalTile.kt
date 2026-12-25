package dev.toolbox.feature.sky

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/**
 * 整行的一块：上面是最强的信号，下面按星座分五列，每列一组信号柱和一个键。
 * 键上的图形就是主图的图例；点一下只看这个星座，再点一下回到全部。五列总在，卫星来去时版面不动。
 */
@Composable
internal fun SignalTile(state: SkyViewUiState, only: Constellation?, onFilter: (Constellation?) -> Unit) {
    val typography = ToolboxTheme.typography
    Column(Modifier.whiteTile().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.sky_signal),
                style = typography.cardTitle,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier.weight(1f).alignByBaseline(),
            )
            FadingReading(
                value = state.shown(only).maxOfOrNull { it.cn0DbHz }?.roundToInt()?.toString(),
                unit = stringResource(R.string.sky_unit_dbhz),
                style = typography.readingStat,
                unitStyle = typography.bodyStrong,
                modifier = Modifier.alignByBaseline(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    val motion = ToolboxTheme.motion
    val style = ToolboxTheme.typography.tag
    val name = stringResource(constellationName(constellation))
    val description = stringResource(R.string.sky_constellation_description, name, satellites.size, satellites.count { it.usedInFix })
    val container by animateColorAsState(if (selected) colors.inkFill else colors.track, motion.controlColor(), label = "sky-key")
    val content by animateColorAsState(if (selected) colors.onInk else colors.ink, motion.controlColor(), label = "sky-key-text")
    val strength = animateFloatAsState(if (dimmed) 0.25f else 1f, motion.stateChange(), label = "sky-bars")
    Column(
        modifier = modifier
            .pressable(onClick = onClick)
            .semantics {
                contentDescription = description
                this.selected = selected
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SignalBars(
            satellites,
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .graphicsLayer { alpha = strength.value },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.row)
                .background(container)
                .heightIn(min = 48.dp)
                .padding(horizontal = 3.dp, vertical = 6.dp)
                .clearAndSetSemantics { },
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Canvas(Modifier.size(13.dp)) { drawSatelliteMarker(constellation, center, 12.dp.toPx(), content) }
            // 高度按不缩小的字留：名字长的缩小了，五个键仍一样高
            Box(Modifier.height(with(LocalDensity.current) { (style.fontSize * 1.4f).toDp() }), Alignment.Center) {
                Text(
                    text = name,
                    style = style,
                    color = content,
                    maxLines = 1,
                    softWrap = false,
                    autoSize = remember(style.fontSize) { TextAutoSize.StepBased(6.sp, style.fontSize, 0.5.sp) },
                )
            }
        }
    }
}

/** 一个星座的信号柱，从强到弱，浅色的没参与定位。居中排；卫星多时柱子变窄。 */
@Composable
private fun SignalBars(satellites: List<Satellite>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    Canvas(modifier) {
        val n = satellites.size
        if (n == 0) return@Canvas
        val pitch = minOf(8.dp.toPx(), size.width / n)
        val w = pitch * 0.64f
        val left = (size.width - pitch * n + pitch - w) / 2
        satellites.forEachIndexed { i, sat ->
            val h = SkyMath.cn0BarFraction(sat.cn0DbHz) * size.height
            drawRoundRect(
                color = if (sat.usedInFix) colors.ink else colors.barInactive,
                topLeft = Offset(left + i * pitch, size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2),
            )
        }
    }
}

private fun constellationName(c: Constellation): Int = when (c) {
    Constellation.GPS -> R.string.sky_gps
    Constellation.BEIDOU -> R.string.sky_beidou
    Constellation.GALILEO -> R.string.sky_galileo
    Constellation.GLONASS -> R.string.sky_glonass
    Constellation.OTHER -> R.string.sky_other
}
