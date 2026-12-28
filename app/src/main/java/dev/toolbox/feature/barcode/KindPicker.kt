package dev.toolbox.feature.barcode

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.circle
import dev.toolbox.ui.components.icon
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.components.roundRect
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxTheme

/** 选生成哪种码：一排四块小图，图形就是那种码的样子，选中的深底白字。 */
@Composable
internal fun KindPicker(selected: CodeKind, onSelect: (CodeKind) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val labels = stringArrayResource(R.array.barcode_kinds)
    val haptic = rememberSelectionHaptic(selected.ordinal, "KindPicker")
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CodeKind.entries.forEach { kind ->
            val on = kind == selected
            val interaction = remember { MutableInteractionSource() }
            val background by animateColorAsState(if (on) colors.inkFill else colors.card, motion.controlColor(), label = "kind-bg")
            val content by animateColorAsState(if (on) colors.onInk else colors.ink, motion.controlColor(), label = "kind-fg")
            Column(
                modifier = Modifier
                    .weight(1f)
                    .selectable(
                        selected = on,
                        role = Role.RadioButton,
                        interactionSource = interaction,
                        indication = null,
                        onClick = {
                            haptic.noteTap(kind.ordinal, selected.ordinal)
                            onSelect(kind)
                        },
                    )
                    .pressScale(interaction)
                    .clip(ToolboxTheme.shapes.card)
                    .background(background)
                    .height(TileHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            ) {
                Icon(kind.glyph, contentDescription = null, tint = content, modifier = Modifier.size(GlyphSize))
                Text(labels[kind.ordinal], style = ToolboxTheme.typography.label, color = content, maxLines = 1, softWrap = false)
            }
        }
    }
}

private val TileHeight = 84.dp
private val GlyphSize = 32.dp

private val CodeKind.glyph: ImageVector
    get() = when (this) {
        CodeKind.TEXT -> QrGlyph
        CodeKind.EAN13 -> EanGlyph
        CodeKind.CODE128 -> Code128Glyph
        CodeKind.WIFI -> WifiGlyph
    }

/** 二维码：三个定位框，右下角三粒模块。 */
private val QrGlyph by lazy {
    icon("QrCode", viewport = 32f) {
        fillEvenOdd {
            for ((x, y) in listOf(3f to 3f, 18f to 3f, 3f to 18f)) {
                roundRect(x, y, 11f, 11f, 3f)
                roundRect(x + 3f, y + 3f, 5f, 5f, 1.2f)
            }
        }
        fill {
            for ((x, y) in listOf(18f to 18f, 24.4f to 18f, 21.2f to 24.4f)) roundRect(x, y, 4.6f, 4.6f, 1.2f)
        }
    }
}

/** 商品条码：两边和中间的线长一截，短线下面是两段数字。 */
private val EanGlyph by lazy {
    icon("Ean13", viewport = 32f) {
        fill {
            for ((x, w) in listOf(3f to 2.4f, 16f to 1.6f, 26.8f to 2.4f)) roundRect(x, 5f, w, 22f, 0.8f)
            for ((x, w) in listOf(7.4f to 1.6f, 11f to 3.2f, 19.6f to 2.4f, 23.6f to 1.6f)) roundRect(x, 5f, w, 15f, 0.8f)
            roundRect(7.4f, 23.4f, 6.8f, 3.4f, 1.6f)
            roundRect(19.6f, 23.4f, 5.6f, 3.4f, 1.6f)
        }
    }
}

/** Code 128：一排等高的粗细线。 */
private val Code128Glyph by lazy {
    icon("Code128", viewport = 32f) {
        fill {
            for ((x, w) in listOf(2f to 3.4f, 7f to 1.6f, 10.4f to 1.6f, 14f to 4f, 19.8f to 1.6f, 23.2f to 3f, 28f to 1.8f)) {
                roundRect(x, 6f, w, 20f, 0.8f)
            }
        }
    }
}

/** Wi-Fi：一个点，上面两道四分之一圆弧。 */
private val WifiGlyph by lazy {
    icon("Wifi", viewport = 32f) {
        for ((r, half) in listOf(8f to 5.66f, 14.5f to 10.25f)) {
            stroke(3.4f) {
                moveTo(16f - half, 25f - half)
                arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16f + half, y1 = 25f - half)
            }
        }
        fill { circle(16f, 24.4f, 2.6f) }
    }
}
