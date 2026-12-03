package dev.toolbox.feature.category

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.ui.color
import dev.toolbox.ui.components.TileGrid
import dev.toolbox.ui.components.ToolTile
import dev.toolbox.ui.components.ToolTileStatus
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 目录里的一张工具卡 → v2 的 [ToolTile]：卡片名（[dev.toolbox.core.catalog.Tool.cardTitle]）、说明、硬件要求标签、
 * 「待做 / 本机不支持」状态。
 *
 * @param liveValue 不为 null 时是深色实时卡（「318 lux · 实时」），只给已实现、不需要权限就有读数的工具。
 */
@Composable
fun CatalogToolTile(
    card: ToolCardUi,
    onTool: (ToolId) -> Unit,
    modifier: Modifier = Modifier,
    liveValue: (() -> String)? = null,
) {
    val tool = card.tool
    ToolTile(
        name = stringResource(tool.cardTitle),
        blurb = stringResource(tool.blurb),
        onClick = { onTool(tool.id) },
        modifier = modifier,
        status = card.status.tileStatus,
        statusLabel = when (card.status) {
            ToolCardStatus.READY -> null
            ToolCardStatus.TODO -> stringResource(R.string.category_todo)
            ToolCardStatus.UNSUPPORTED -> stringResource(R.string.category_unsupported)
        },
        requirement = tool.tag?.let { stringResource(it) },
        liveValue = liveValue.takeIf { card.clickable },
        accentColor = tool.category.color.container,
    )
}

/**
 * 两列工具卡（[TileGrid]，同一行等高）。分类页按栏各用一个；数据源页「用到它的工具」目前也在用，
 * 那边换成新稿的工具药丸以后，这个函数可以删掉。
 */
@Composable
fun ToolCardGrid(
    cards: List<ToolCardUi>,
    onTool: (ToolId) -> Unit,
    modifier: Modifier = Modifier,
    liveValue: (ToolCardUi) -> (() -> String)? = { null },
) {
    TileGrid(itemCount = cards.size, modifier = modifier) { i ->
        CatalogToolTile(cards[i], onTool, liveValue = liveValue(cards[i]))
    }
}

private val ToolCardStatus.tileStatus: ToolTileStatus
    get() = when (this) {
        ToolCardStatus.READY -> ToolTileStatus.Available
        ToolCardStatus.TODO -> ToolTileStatus.Todo
        ToolCardStatus.UNSUPPORTED -> ToolTileStatus.Unsupported
    }

@Preview(name = "工具卡", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun ToolCardGridPreview() {
    ToolboxTheme(reducedMotion = true) {
        ToolCardGrid(
            cards = listOf(
                ToolCardUi(ToolCatalog[ToolId.LIGHT_METER], ToolCardStatus.READY),
                ToolCardUi(ToolCatalog[ToolId.SOUND_LEVEL], ToolCardStatus.READY),
                ToolCardUi(ToolCatalog[ToolId.PITCH], ToolCardStatus.TODO),
                ToolCardUi(ToolCatalog[ToolId.AR_MEASURE], ToolCardStatus.UNSUPPORTED),
                ToolCardUi(ToolCatalog[ToolId.WIFI_RTT], ToolCardStatus.TODO),
            ),
            onTool = {},
            modifier = Modifier.padding(20.dp),
            liveValue = { if (it.tool.id == ToolId.LIGHT_METER) ({ "318 lux" }) else null },
        )
    }
}
