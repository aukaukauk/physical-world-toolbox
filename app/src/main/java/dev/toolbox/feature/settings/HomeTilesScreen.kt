package dev.toolbox.feature.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.home.HomeFormat
import dev.toolbox.feature.home.HomeTiles
import dev.toolbox.feature.home.LiveTile
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.TickMark
import dev.toolbox.ui.components.TickState
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/** 设置里的「首页读数」。[initialSlot] 是进来时选中第几格：从首页长按进来的就是按的那一格。 */
@Composable
fun HomeTilesRoute(initialSlot: Int, nav: AppNavigator) {
    val vm = appViewModel { HomeTilesViewModel(it.sources, it.settings) }
    val tiles by vm.tiles.collectAsStateWithLifecycle()
    val live = vm.live.collectAsStateWithLifecycle()
    var slot by rememberSaveable { mutableIntStateOf(initialSlot) }
    HomeTilesScreen(
        tiles = tiles,
        available = vm.available,
        slot = slot.coerceIn(0, (tiles.size - 1).coerceAtLeast(0)),
        live = { live.value },
        onBack = nav::back,
        onSlot = { slot = it },
        onChoose = vm::choose,
    )
}

/**
 * 换首页三格读数：上面点要换的那一格，下面选换成什么。选了别的格里已有的，两格对调。
 *
 * @param live 全部候选的实时读数，一秒最多变十次。传函数：由写数字的控件自己读，页面不重组。
 */
@Composable
fun HomeTilesScreen(
    tiles: List<LiveTile>,
    available: List<LiveTile>,
    slot: Int,
    live: () -> Map<LiveTile, Float>,
    onBack: () -> Unit,
    onSlot: (Int) -> Unit,
    onChoose: (slot: Int, tile: LiveTile) -> Unit,
    modifier: Modifier = Modifier,
) {
    ToolScaffold(
        title = stringResource(R.string.settings_home_tiles),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        val slotHaptic = rememberSelectionHaptic(slot, "HomeTiles.slot")
        ReadingCardRow(Modifier.selectableGroup()) {
            tiles.forEachIndexed { i, tile ->
                SlotCard(tile, selected = i == slot, live = live, onClick = {
                    slotHaptic.noteTap(i, slot)
                    onSlot(i)
                })
            }
        }
        val chosen = available.indexOf(tiles.getOrNull(slot))
        val haptic = rememberSelectionHaptic(chosen, "HomeTiles.tile")
        SettingGroup(Modifier.selectableGroup()) {
            available.forEachIndexed { i, tile ->
                CandidateRow(
                    tile = tile,
                    selected = i == chosen,
                    inUse = tile in tiles,
                    live = live,
                    onClick = {
                        haptic.noteTap(i, chosen)
                        onChoose(slot, tile)
                    },
                )
            }
        }
    }
}

/** 上面的一格，样子和首页的读数卡一样；选中的深底白字。 */
@Composable
private fun SlotCard(tile: LiveTile, selected: Boolean, live: () -> Map<LiveTile, Float>, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val background by animateColorAsState(if (selected) colors.inkFill else colors.card, motion.controlColor(), label = "slot-bg")
    val primary by animateColorAsState(if (selected) colors.onInk else colors.ink, motion.controlColor(), label = "slot-fg")
    val secondary by animateColorAsState(
        if (selected) colors.onInkSecondary else colors.inkSecondary, motion.controlColor(), label = "slot-label",
    )
    val interaction = remember { MutableInteractionSource() }
    val missing = stringResource(R.string.value_missing)
    // 单位不会变；指南针写的是方位，转到另一个方位才变
    val caption by rememberStructure(tile, live) { HomeFormat.liveCaption(tile, live()[tile]) }
    // 方位当时就换，度数和它一起换，写法和首页一样
    val number = remember(live, tile, caption, missing) { { live()[tile]?.let { HomeFormat.liveNumber(tile, it) } ?: missing } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .pressScale(interaction)
            .background(background, ToolboxTheme.shapes.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(tile.label), style = typography.label.headingLineBreak(), color = secondary)
        NumericText(
            text = rememberPacedText(source = number),
            style = typography.readingCard,
            color = primary,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(caption), style = typography.label, color = secondary)
    }
}

/** 下面的一个候选：名称、现在的值；三格里在用的都打勾，正在换的那一格深、另外两格浅。 */
@Composable
private fun CandidateRow(
    tile: LiveTile,
    selected: Boolean,
    inUse: Boolean,
    live: () -> Map<LiveTile, Float>,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val interaction = remember { MutableInteractionSource() }
    val inUseText = stringResource(R.string.settings_tile_in_use)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { if (inUse && !selected) stateDescription = inUseText }
            .selectable(selected, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .pressScale(interaction)
            .padding(horizontal = ToolboxDimens.ScreenPadding, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(tile.label), style = typography.cardTitle, color = colors.ink, modifier = Modifier.weight(1f))
        CandidateValue(tile, live)
        TickMark(
            when {
                selected -> TickState.SELECTED
                inUse -> TickState.IN_USE
                else -> TickState.NONE
            },
        )
    }
}

@Composable
private fun CandidateValue(tile: LiveTile, live: () -> Map<LiveTile, Float>) {
    val missing = stringResource(R.string.value_missing)
    // 角度的数字自己带着「°」，别的把单位接在后面；单位不跟着读数变
    val unit = if (tile == LiveTile.LEVEL || tile == LiveTile.COMPASS) "" else "\u00A0" + stringResource(HomeFormat.liveCaption(tile, null))
    NumericText(
        text = rememberPacedText { live()[tile]?.let { HomeFormat.liveNumber(tile, it) + unit } ?: missing },
        style = ToolboxTheme.typography.readingInline,
        color = ToolboxTheme.colors.inkSecondary,
        autoShrink = false,
    )
}

// ── 预览 ──

private val previewLive = mapOf(
    LiveTile.LIGHT to 318f, LiveTile.LEVEL to 1.2f, LiveTile.COMPASS to 87f, LiveTile.G_FORCE to 1f,
    LiveTile.PRESSURE to 1013.2f, LiveTile.MAGNETIC to 46f, LiveTile.BATTERY_LEVEL to 82f, LiveTile.BATTERY_TEMPERATURE to 31.5f,
)

@Preview(name = "首页读数", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "首页读数 · 窄屏大字", widthDp = 360, heightDp = 780, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun HomeTilesPreview() = ToolboxTheme(reducedMotion = true) {
    HomeTilesScreen(
        tiles = HomeTiles.resolve(listOf("LIGHT", "PRESSURE", "COMPASS"), LiveTile.entries),
        available = LiveTile.entries, slot = 1, live = { previewLive }, onBack = {}, onSlot = {}, onChoose = { _, _ -> },
    )
}

@Preview(name = "首页读数 · 等读数", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun HomeTilesWaitingPreview() = ToolboxTheme(reducedMotion = true) {
    val available = listOf(LiveTile.LEVEL, LiveTile.BATTERY_LEVEL)
    HomeTilesScreen(
        tiles = available, available = available, slot = 0, live = { emptyMap() }, onBack = {}, onSlot = {}, onChoose = { _, _ -> },
    )
}
