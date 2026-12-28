package dev.toolbox.feature.level

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.measure.Tilt
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.atan2

/** 水平仪入口。签名固定，导航图直接调用。 */
@Composable
fun LevelRoute(nav: AppNavigator) {
    val vm = appViewModel { LevelViewModel(it.sources) }
    // 页面展开完才订阅重力传感器：转场里是完整的版式（读数「—」、没有气泡），不在容器变换中间逐帧重组
    val state by vm.state.collectAsStateWhenSettled()
    // 气泡的轨迹每秒换 60 次，位置每个显示帧都变（带一点惯性）：只把 State 传下去，在绘制阶段读，不在这里读 value
    val trajectory = vm.bubble.collectAsStateWhenSettled()
    val bubble = rememberBubblePose { trajectory.value }
    LevelScreen(
        state = state,
        bubble = { bubble.value },
        onBack = nav::back,
        onToggleHold = vm::toggleHold,
        onZero = vm::zero,
    )
}

/**
 * 水平仪页面，只收状态。
 *
 * @param bubble 气泡位置，每个显示帧都可能不同；只在绘制阶段调用。
 */
@Composable
internal fun LevelScreen(
    state: LevelUiState,
    bubble: () -> BubblePose,
    onBack: () -> Unit,
    onToggleHold: () -> Unit,
    onZero: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val available = state.sensor != LevelSensor.NONE
    // 调平的那一刻轻轻一下，和仪表区变深色同一个判定；离开 1° 以外才重新上膛，报出后 0.4 s 内的抖动不算离开
    val levelDetector = remember { ArrivalDetector() }
    ArrivalHaptic(levelDetector, inside = state.isLevel, beyondExit = state.farFromLevel, origin = "level.arrive")
    ToolScaffold(
        title = stringResource(R.string.tool_level),
        onBack = onBack,
        backContentDescription = stringResource(R.string.level_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.level_show_info),
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.held) R.string.level_held else R.string.level_hold),
                        onClick = onToggleHold,
                        active = state.held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = available,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.zeroed) R.string.level_zero_again else R.string.level_zero),
                        onClick = onZero,
                        enabled = state.canZero,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.level_info_title),
                closeContentDescription = stringResource(R.string.level_close_info),
                rows = levelInfoRows(state.sensor),
            )
        },
    ) {
        if (!available) {
            NoteCard(label = null, text = stringResource(R.string.level_no_sensor))
            return@ToolScaffold
        }
        LevelStage(state = state, bubble = bubble)
        val tilt = state.tilt?.takeUnless { state.tooSteep }
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.level_tilt),
                value = tilt?.let { LevelMath.formatMagnitude(it.total) } ?: missing,
                size = ReadingCardSize.Large,
            )
            ReadingCard(
                label = stringResource(R.string.level_x),
                value = tilt?.let { LevelMath.formatSigned(it.x) } ?: missing,
                size = ReadingCardSize.Large,
            )
            ReadingCard(
                label = stringResource(R.string.level_y),
                value = tilt?.let { LevelMath.formatSigned(it.y) } ?: missing,
                size = ReadingCardSize.Large,
            )
        }
    }
}

/**
 * 正方形仪表区：两圈参考环、十字线、中心环、气泡。
 * 气泡有一点惯性（[BubbleMotion]），跑得快时顺着方向拉长。调平后深色从中心涌开、铺满整块，中心环放大（强回弹）；
 * 离开水平时深色收回中心。只有「没有读数、太陡 ↔ 有读数」时气泡淡入淡出。
 * 都在绘制阶段读取，不引起重组。
 */
@Composable
private fun LevelStage(state: LevelUiState, bubble: () -> BubblePose) {
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val level = state.isLevel
    val pour = animateFloatAsState(if (level) 1f else 0f, motion.colorPour(), label = "level-pour")
    val ringScale = animateFloatAsState(if (level) 1.18f else 1f, motion.stateEmphasis(), label = "level-ring")

    val presence = rememberPresence(state.tilt != null && !state.tooSteep)
    // 气泡最后的位置，淡出时还画在那里；只在绘制阶段读写，不是状态
    val lastBubble = remember { arrayOf(BubblePose.Hidden) }
    val spread = remember { Path() }

    // 状态不另外贴标签：调平了整块变深色，太陡了中间有字。读屏听不到颜色，把状态接在说明后面
    val status = stringResource(
        when {
            state.tilt == null -> R.string.level_status_waiting
            state.tooSteep -> R.string.level_status_out_of_range
            level -> R.string.level_status_level
            else -> R.string.level_status_not_level
        },
    )
    val description = stringResource(R.string.level_stage_description) + "，" + status

    InstrumentStage(containerColor = category.container) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description },
        ) {
            val pose = bubble().takeIf { it.visible }?.also { lastBubble[0] = it } ?: lastBubble[0]
            val filled = pour.value
            if (filled < 1f) drawDial(colors.ink, ringScale.value, pose, presence.value)
            if (filled > 0f) {
                // 铺开的深色圆里是反过来的颜色，圆外还是原来的
                val radius = size.maxDimension * POUR_REACH * filled
                spread.reset()
                spread.addOval(Rect(center, radius))
                clipPath(spread) {
                    drawRect(colors.inkFill)
                    drawDial(category.container, ringScale.value, pose, presence.value)
                }
            }
        }
        // 盖在仪表区中间，不占版面：只淡入淡出。判定带回差（LevelMath.tooSteep），在 45° 附近抖动时不会一直开合
        AnimatedVisibility(
            visible = state.tooSteep,
            enter = fadeIn(motion.itemFade()),
            exit = fadeOut(motion.itemFade()),
        ) {
            Text(
                text = stringResource(R.string.level_too_steep),
                style = ToolboxTheme.typography.bodyStrong,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 40.dp)
                    .clip(ToolboxTheme.shapes.card)
                    .background(category.container)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

/** 用一种颜色画整个表盘：参考环、十字线、中心环和气泡。 */
private fun DrawScope.drawDial(mark: Color, ringScale: Float, pose: BubblePose, presence: Float) {
    val s = size.minDimension / LevelMath.STAGE_UNITS
    val c = center
    val guide = mark.copy(alpha = mark.alpha * 0.22f)
    // 参考环：外径 290 / 190，线宽 3（CSS 的边框画在内侧）
    drawCircle(guide, radius = (145f - 1.5f) * s, center = c, style = Stroke(3f * s))
    drawCircle(guide, radius = (95f - 1.5f) * s, center = c, style = Stroke(3f * s))
    // 十字线：290 × 3
    drawRect(guide, topLeft = Offset(c.x - 145f * s, c.y - 1.5f * s), size = Size(290f * s, 3f * s))
    drawRect(guide, topLeft = Offset(c.x - 1.5f * s, c.y - 145f * s), size = Size(3f * s, 290f * s))
    // 中心环：外径 84，线宽 4
    drawCircle(mark, radius = (42f - 2f) * s * ringScale, center = c, style = Stroke(4f * s * ringScale))
    if (!pose.visible) return
    // 气泡：直径 60，跑动时顺着方向拉长、垂直方向收窄，面积不变
    val at = Offset(c.x + pose.x * s, c.y + pose.y * s)
    val long = 1f + pose.stretch
    withTransform({
        rotate(Math.toDegrees(atan2(pose.vy, pose.vx).toDouble()).toFloat(), at)
        scale(long, 1f / long, at)
    }) {
        drawCircle(mark, radius = 30f * s, center = at, alpha = presence)
    }
}

/** 深色铺满时圆的半径是边长的几倍：盖得住四个角（√2 / 2 ≈ 0.71）。 */
private const val POUR_REACH = 0.72f

/** 白色说明卡片：[label] 加粗在前，后面是说明。 */
@Composable
private fun NoteCard(label: String?, text: String) {
    val colors = ToolboxTheme.colors
    val annotated = buildAnnotatedString {
        if (label != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, color = colors.ink)) { append(label) }
            append(' ')
        }
        append(text)
    }
    Text(
        text = annotated,
        style = ToolboxTheme.typography.note,
        color = colors.inkSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    )
}

@Composable
private fun levelInfoRows(sensor: LevelSensor) = listOf(
    InfoSheetRow(stringResource(R.string.level_info_what_label), stringResource(R.string.level_info_what)),
    InfoSheetRow(
        stringResource(R.string.level_source_label),
        stringResource(if (sensor == LevelSensor.GRAVITY) R.string.level_source_gravity else R.string.level_source_accelerometer),
    ),
    InfoSheetRow(stringResource(R.string.level_info_range_label), stringResource(R.string.level_info_range)),
    InfoSheetRow(stringResource(R.string.level_info_error_label), stringResource(R.string.level_info_error)),
    InfoSheetRow(stringResource(R.string.level_info_failure_label), stringResource(R.string.level_info_failure)),
)

// ── 预览 ──

@Composable
private fun LevelPreviewFrame(state: LevelUiState, bubble: LevelBubble) {
    ToolboxTheme(reducedMotion = true) {
        LevelScreen(state, bubble = { BubblePose.at(bubble) }, onBack = {}, onToggleHold = {}, onZero = {})
    }
}

@Preview(name = "未水平", widthDp = 390, heightDp = 844)
@Composable
private fun LevelNotLevelPreview() {
    LevelPreviewFrame(
        LevelUiState(tilt = Tilt(1.2f, -0.8f, 1.44f)),
        LevelBubble(1.2f, -0.8f, true),
    )
}

@Preview(name = "已水平 · 已锁定", widthDp = 390, heightDp = 844)
@Composable
private fun LevelLevelPreview() {
    LevelPreviewFrame(
        LevelUiState(tilt = Tilt(0.2f, -0.1f, 0.22f), held = true, zeroed = true),
        LevelBubble(0.2f, -0.1f, true),
    )
}

@Preview(name = "太陡 · 360 dp", widthDp = 360, heightDp = 740)
@Composable
private fun LevelTooSteepPreview() {
    LevelPreviewFrame(
        LevelUiState(tilt = Tilt(2f, 80f, 80f), tooSteep = true),
        LevelBubble.Hidden,
    )
}

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun LevelNoSensorPreview() {
    LevelPreviewFrame(LevelUiState(sensor = LevelSensor.NONE), LevelBubble.Hidden)
}
