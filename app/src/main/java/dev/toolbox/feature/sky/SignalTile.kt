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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 整行的一块，一行一个星座：图形、名称、每颗卫星一根信号柱、颗数。
 * 行首的图形就是主图的图例；点一行只看这个星座，再点一下回到全部。五行总在，卫星来去时版面不动。
 */
@Composable
internal fun SignalTile(state: SkyViewUiState, only: Constellation?, onFilter: (Constellation?) -> Unit) {
    // 五行的柱子用同一个间距，长短可以直接比
    val slots = Constellation.entries.maxOf { state.shown(it).size }.coerceAtLeast(MIN_SLOTS)
    Column(Modifier.whiteTile().padding(8.dp)) {
        for (constellation in Constellation.entries) {
            ConstellationRow(
                constellation = constellation,
                satellites = state.shown(constellation),
                received = state.received,
                slots = slots,
                selected = only == constellation,
                dimmed = only != null && only != constellation,
                onClick = { onFilter(if (only == constellation) null else constellation) },
            )
        }
    }
}

@Composable
private fun ConstellationRow(
    constellation: Constellation,
    satellites: List<Satellite>,
    received: Boolean,
    slots: Int,
    selected: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val name = stringResource(constellationName(constellation))
    val description = stringResource(R.string.sky_constellation_description, name, satellites.size, satellites.count { it.usedInFix })
    // 没选中时是同一个颜色的全透明，不是 Transparent：过渡中间不发灰
    val container by animateColorAsState(colors.inkFill.copy(alpha = if (selected) 1f else 0f), motion.controlColor(), label = "sky-row")
    val content by animateColorAsState(if (selected) colors.onInk else colors.ink, motion.controlColor(), label = "sky-row-content")
    val strength = animateFloatAsState(if (dimmed) DIMMED_ALPHA else 1f, motion.stateChange(), label = "sky-row-strength")
    // 名称和颗数的宽度按字号留死（先换成 dp 再乘：大字体的放大不是线性的）：五行的柱子从同一条线开始，颗数变成两位也不挤柱子
    val density = LocalDensity.current
    val nameWidth = with(density) { typography.bodyStrong.fontSize.toDp() * NAME_EMS }
    val countWidth = with(density) { typography.readingStat.fontSize.toDp() * COUNT_EMS }
    Row(
        modifier = Modifier
            .pressable(onClick = onClick)
            .semantics {
                contentDescription = description
                this.selected = selected
            }
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.row)
            .background(container)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp)
            .graphicsLayer { alpha = strength.value }
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(20.dp)) { drawSatelliteMarker(constellation, center, 18.dp.toPx(), content) }
        Text(name, style = typography.bodyStrong, color = content, maxLines = 1, softWrap = false, modifier = Modifier.width(nameWidth))
        SignalBars(satellites, slots, content, Modifier.weight(1f).height(34.dp))
        Box(Modifier.width(countWidth), Alignment.CenterEnd) {
            FadingReading(
                value = if (received) satellites.size.toString() else null,
                unit = stringResource(R.string.sky_count_unit),
                style = typography.readingStat,
                unitStyle = typography.bodyStrong,
                color = content,
            )
        }
    }
}

/** 一个星座的信号柱，从强到弱，浅色的没参与定位。[slots] 是整行排得下几根；卫星多时柱子变窄。 */
@Composable
private fun SignalBars(satellites: List<Satellite>, slots: Int, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val pitch = size.width / slots
        val w = minOf(pitch * 0.6f, 9.dp.toPx())
        satellites.forEachIndexed { i, sat ->
            val h = (SkyMath.cn0BarFraction(sat.cn0DbHz) * size.height).coerceAtLeast(w)
            drawRoundRect(
                color = if (sat.usedInFix) color else color.copy(alpha = color.alpha * UNUSED_ALPHA),
                topLeft = Offset(i * pitch, size.height - h),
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

/** 卫星少的时候也按这么多根排，柱子不会忽宽忽窄。 */
private const val MIN_SLOTS = 8
private const val UNUSED_ALPHA = 0.3f
private const val DIMMED_ALPHA = 0.35f

/** 名称放得下「格洛纳斯」四个字，颗数放得下「12 颗」。单位是各自字号的倍数。 */
private const val NAME_EMS = 4.2f
private const val COUNT_EMS = 2.3f
