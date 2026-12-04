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
import dev.toolbox.core.nav.Routes
import dev.toolbox.ui.color
import dev.toolbox.ui.components.TileGrid
import dev.toolbox.ui.components.ToolTile
import dev.toolbox.ui.components.ToolTileStatus
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 目录里的一张工具卡 → v2 的 [ToolTile]：卡片名（[dev.toolbox.core.catalog.Tool.cardTitle]）、说明、硬件要求标签、
 * 「待做 / 本机不支持」状态。
 *
 * 分类页每一栏用 [TileGrid] 两列排这些卡，同一行等高；一栏是单数张时最后一张横跨整行（[wide]）。
 *
 * @param liveValue 不为 null 时是深色实时卡（「318 lx · 实时」），只给已实现、不需要权限就有读数的工具。
 * @param wide 横跨整行的横排版式，传 [dev.toolbox.ui.components.TileGridScope.isWide]。
 */
@Composable
fun CatalogToolTile(
    card: ToolCardUi,
    onTool: (ToolId) -> Unit,
    modifier: Modifier = Modifier,
    liveValue: (() -> String)? = null,
    wide: Boolean = false,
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
        wide = wide,
        sharedKey = Routes.tool(tool.id).takeIf { card.clickable },
    )
}

private val ToolCardStatus.tileStatus: ToolTileStatus
    get() = when (this) {
        ToolCardStatus.READY -> ToolTileStatus.Available
        ToolCardStatus.TODO -> ToolTileStatus.Todo
        ToolCardStatus.UNSUPPORTED -> ToolTileStatus.Unsupported
    }

@Preview(name = "工具卡", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun CatalogToolTilePreview() {
    val cards = listOf(
        ToolCardUi(ToolCatalog[ToolId.LIGHT_METER], ToolCardStatus.READY),
        ToolCardUi(ToolCatalog[ToolId.SOUND_LEVEL], ToolCardStatus.READY),
        ToolCardUi(ToolCatalog[ToolId.PITCH], ToolCardStatus.TODO),
        ToolCardUi(ToolCatalog[ToolId.AR_MEASURE], ToolCardStatus.UNSUPPORTED),
        ToolCardUi(ToolCatalog[ToolId.WIFI_RTT], ToolCardStatus.TODO),
    )
    ToolboxTheme(reducedMotion = true) {
        // 五张：最后一张（Wi-Fi RTT 测距）横跨整行
        TileGrid(itemCount = cards.size, modifier = Modifier.padding(20.dp), widenLast = true) { i ->
            val card = cards[i]
            CatalogToolTile(
                card,
                onTool = {},
                liveValue = { "318 lx" }.takeIf { card.tool.id == ToolId.LIGHT_METER },
                wide = isWide,
            )
        }
    }
}
