package dev.toolbox.feature.hid

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.blescan.MenuRow
import dev.toolbox.feature.blescan.RowsTile
import dev.toolbox.ui.color
import dev.toolbox.ui.components.RowChevron
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 蓝牙遥控的首页：上面一台电脑，写着连没连、连着谁；下面是五种用法的入口。选设备的单子也在这里。
 */

/** 五种用法的入口：翻页、媒体、鼠标、键入两个一排，脚本单独一行。没连上也能进去看。 */
@Composable
internal fun ModeTiles(onOpen: (HidTab) -> Unit) {
    val names = stringArrayResource(R.array.hid_tabs)
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        for (pair in HidTab.entries.filter { it != HidTab.SCRIPT }.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                for (mode in pair) {
                    Column(
                        Modifier
                            .weight(1f)
                            .pressable { onOpen(mode) }
                            .whiteTile()
                            .heightIn(min = 100.dp)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        ModeIcon(mode)
                        Text(names[mode.ordinal], style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
                    }
                }
            }
        }
        Row(
            Modifier
                .pressable { onOpen(HidTab.SCRIPT) }
                .whiteTile()
                .heightIn(min = 64.dp)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeIcon(HidTab.SCRIPT)
            Text(names[HidTab.SCRIPT.ordinal], Modifier.weight(1f), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
            RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
        }
    }
}

/** 一种用法的图形，左边和下面的字对齐；纯装饰。 */
@Composable
private fun ModeIcon(mode: HidTab) {
    val ink = ToolboxTheme.colors.ink
    Canvas(Modifier.size(30.dp)) {
        val u = size.width / 30f
        fun stroke(vararg xy: Float) = drawPath(
            Path().apply {
                moveTo(xy[0] * u, xy[1] * u)
                for (i in 2 until xy.size step 2) lineTo(xy[i] * u, xy[i + 1] * u)
            },
            ink,
            style = Stroke(4.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        when (mode) {
            HidTab.PRESENTER -> {
                stroke(9f, 7f, 2.5f, 15f, 9f, 23f)
                stroke(21f, 7f, 27.5f, 15f, 21f, 23f)
            }
            HidTab.MEDIA -> {
                val play = Path().apply {
                    moveTo(3.5f * u, 5f * u)
                    lineTo(19.5f * u, 15f * u)
                    lineTo(3.5f * u, 25f * u)
                    close()
                }
                drawPath(play, ink)
                drawPath(play, ink, style = Stroke(3f * u, join = StrokeJoin.Round))
            }
            HidTab.MOUSE -> pointerArrow(ink, Offset(3f * u, 3f * u), 16f * u, 2.6f * u)
            HidTab.TYPING -> {
                stroke(3f, 6f, 23f, 6f)
                stroke(13f, 6f, 13f, 25f)
            }
            HidTab.SCRIPT -> {
                stroke(3f, 6f, 19f, 6f)
                stroke(3f, 15f, 25f, 15f)
                stroke(3f, 24f, 13f, 24f)
            }
        }
    }
}

/** 鼠标箭头：[at] 是尖的位置，[k] 是箭头的宽，[round] 是把角磨圆的描边。 */
internal fun DrawScope.pointerArrow(color: Color, at: Offset, k: Float, round: Float) {
    val arrow = Path().apply {
        ARROW.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(at.x + x * k, at.y + y * k) else lineTo(at.x + x * k, at.y + y * k) }
        close()
    }
    drawPath(arrow, color)
    drawPath(arrow, color, style = Stroke(round, join = StrokeJoin.Round))
}

private val ARROW = listOf(0f to 0f, 0f to 1.42f, 0.33f to 1.1f, 0.56f to 1.6f, 0.78f to 1.5f, 0.55f to 1.01f, 1f to 1f)

/** 一台电脑，屏幕上写着连接走到了哪一步；连上以后亮起来，写对方的名字。读屏由外层念。 */
@Composable
internal fun LinkedComputer(state: HidUiState) {
    val card = ToolboxTheme.colors.card
    val motion = ToolboxTheme.motion
    // 亮度只在绘制时读
    val light = animateFloatAsState(if (state.link.connected) 1f else 0.4f, motion.stateChange(), label = "hid-screen")
    Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(ScreenWidth, ScreenWidth * 0.64f)
                .clip(ToolboxTheme.shapes.tile)
                .drawBehind { drawRect(card, alpha = light.value) }
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = state,
                contentKey = ::hidStage,
                transitionSpec = { motion.contentSwap() },
                contentAlignment = Alignment.Center,
                label = "hid-screen-text",
            ) { ScreenText(it) }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.size(ScreenWidth * 1.26f, 14.dp).clip(CircleShape).drawBehind { drawRect(card, alpha = light.value) })
    }
}

private val ScreenWidth = 218.dp

@Composable
private fun ScreenText(state: HidUiState) {
    val link = state.link
    when (hidStage(state)) {
        HidStage.IDLE -> ScreenLines(stringResource(R.string.hid_state_idle))
        HidStage.FAILED -> ScreenLines(stringResource(R.string.hid_state_failed))
        // 在电脑上要选的就是本机的蓝牙名
        HidStage.WAIT_NEW_HOST -> ScreenLines(stringResource(R.string.hid_wait_new_host), state.bluetoothName)
        HidStage.CONNECTING -> ScreenLines(stringResource(R.string.hid_state_connecting_short), state.pending?.name ?: link.hostName)
        HidStage.CONNECTED -> ScreenLines(
            link.hostName ?: link.hostAddress?.let { stringResource(R.string.hid_address_tail, macTail(it)) } ?: stringResource(R.string.hid_host_unnamed),
        )
    }
}

@Composable
private fun ScreenLines(text: String, detail: String? = null) = Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(4.dp),
) {
    val typography = ToolboxTheme.typography
    Text(
        text,
        // 电脑的名字常常有十几个字符，换小一号
        style = if (text.length > LONG_NAME) typography.unitMedium else typography.unitLarge,
        color = ToolboxTheme.colors.ink,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (detail != null) {
        Text(detail, style = typography.bodyStrong, color = ToolboxTheme.colors.ink, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private const val LONG_NAME = 10

// ── 选设备 ──

/** 「连接到」：配对过的设备，点一台就连；最下面是添加新设备。关掉就是不连了。 */
@Composable
internal fun HostSheet(visible: Boolean, state: HidUiState, onConnect: (HidHost) -> Unit, onDiscoverable: () -> Unit, onDismiss: () -> Unit) {
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = Category.WIRELESS.color.container,
        title = stringResource(R.string.hid_pick_title),
        closeContentDescription = stringResource(R.string.hid_script_close),
    ) {
        RowsTile {
            state.shownHosts.forEach { host -> key(host.address) { HostRow(host) { onConnect(host) } } }
            MenuRow(stringResource(R.string.hid_discoverable), onClick = onDiscoverable)
        }
    }
}

/** 一台配对过的设备：名称和是哪一类；分不出类的写地址末两段。 */
@Composable
private fun HostRow(host: HidHost, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = host.name ?: stringResource(R.string.hid_host_unnamed)
    val caption = kindText(host.kind)?.let { stringResource(it) } ?: stringResource(R.string.hid_address_tail, macTail(host.address))
    val description = stringResource(R.string.hid_host_description, name, caption)
    Row(
        modifier = Modifier
            .pressable(onClickLabel = stringResource(R.string.hid_host_action), onClick = onClick)
            .semantics { contentDescription = description }
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(name, style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
    }
}

@StringRes
private fun kindText(kind: HostKind): Int? = when (kind) {
    HostKind.COMPUTER -> R.string.hid_kind_computer
    HostKind.PHONE -> R.string.hid_kind_phone
    HostKind.AUDIO -> R.string.hid_kind_audio
    HostKind.WEARABLE -> R.string.hid_kind_wearable
    HostKind.OTHER -> null
}
