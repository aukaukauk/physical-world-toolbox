package dev.toolbox.feature.level

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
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
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import kotlin.math.min

/** 水平仪入口。签名固定，导航图直接调用。 */
@Composable
fun LevelRoute(nav: AppNavigator) {
    val vm = appViewModel { LevelViewModel(it.sources) }
    // 页面展开完才订阅重力传感器：转场里是完整的版式（读数「—」、没有气泡），不在容器变换中间逐帧重组
    val state by vm.state.collectAsStateWhenSettled()
    // 气泡的轨迹每秒换 60 次，位置每个显示帧都变：只把 State 传下去，在绘制阶段读，不在这里读 value（否则整屏跟着重组）
    val trajectory = vm.bubble.collectAsStateWhenSettled()
    val bubble = rememberTrajectoryValue { trajectory.value }
    LevelScreen(
        state = state,
        bubble = { bubble.value ?: LevelBubble.Hidden },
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
fun LevelScreen(
    state: LevelUiState,
    bubble: () -> LevelBubble,
    onBack: () -> Unit,
    onToggleHold: () -> Unit,
    onZero: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val available = state.sensor != LevelSensor.NONE
    // 调平的那一刻轻轻一下，和仪表区反色同一个判定；离开 1° 以外才重新上膛，报出后 0.4 s 内的抖动不算离开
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
                        text = stringResource(R.string.level_zero),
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
                rows = levelInfoRows(),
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
                dark = true,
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
        val source = stringResource(
            if (state.sensor == LevelSensor.GRAVITY) R.string.level_source_gravity else R.string.level_source_accelerometer,
        )
        NoteCard(
            label = stringResource(R.string.level_source_label),
            text = if (state.zeroed) source + stringResource(R.string.level_source_zeroed) else source,
        )
    }
}

/**
 * 正方形仪表区：两圈参考环、十字线、中心环、气泡。
 * 调平后整块反色、中心环放大（状态反馈的强回弹）。气泡位置每帧直接画最新值，不再加跟随动画：
 * 读数本身已经是每帧一条（ViewModel 按帧合并），再补 90 ms 的过渡只会让气泡落后于手。
 * 在绘制阶段读取，不引起重组。
 */
@Composable
private fun LevelStage(state: LevelUiState, bubble: () -> LevelBubble) {
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val level = state.isLevel
    val stageBg = if (level) colors.inkFill else category.container
    val markTarget = if (level) category.container else colors.ink
    val mark by animateColorAsState(markTarget, motion.stateChange(), label = "level-mark")
    val ringScale by animateFloatAsState(if (level) 1.18f else 1f, motion.stateEmphasis(), label = "level-ring")

    val labels = listOf(
        stringResource(R.string.level_status_waiting),
        stringResource(R.string.level_status_out_of_range),
        stringResource(R.string.level_status_level),
        stringResource(R.string.level_status_not_level),
    )
    val status = when {
        state.tilt == null -> labels[0]
        state.tooSteep -> labels[1]
        level -> labels[2]
        else -> labels[3]
    }
    val description = stringResource(R.string.level_stage_description)
    // 状态标签的实际大小：参考环按它缩小，不压到标签下面。只在绘制阶段读
    var chipSize by remember { mutableStateOf(IntSize.Zero) }
    // 四种状态的文字宽度：避让时标签宽度按最宽的那条算（实际宽度加上它和当前这条的差），
    // 环的大小只随字号、屏宽变，状态换了（等待读数 → 未水平、越过 45° 又回来）不跟着缩放
    val chipStyle = ToolboxTheme.typography.chip
    val measurer = rememberTextMeasurer()
    val labelWidths = remember(measurer, chipStyle, labels) {
        labels.associateWith { measurer.measure(it, chipStyle).size.width }
    }
    val chipWidening = labelWidths.values.max() - labelWidths.getValue(status)

    InstrumentStage(containerColor = stageBg) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description },
        ) {
            val fit = size.minDimension / LevelMath.STAGE_UNITS
            val c = center
            // 外环外半径 145：环离最宽的标签边缘至少留 4 dp，大字体下标签变长时整个仪表等比缩小
            val s = if (chipSize == IntSize.Zero) {
                fit
            } else {
                val inset = ChipInset.toPx()
                val chipWidth = (chipSize.width + chipWidening).toFloat()
                val clearance = LevelMath.chipClearance(c.x, c.y, inset, inset, chipWidth, chipSize.height.toFloat())
                min(fit, ((clearance - 4.dp.toPx()) / 145f).coerceAtLeast(0f))
            }
            val guide = mark.copy(alpha = mark.alpha * 0.22f)
            // 参考环：外径 290 / 190，线宽 3（CSS 的边框画在内侧）
            drawCircle(guide, radius = (145f - 1.5f) * s, center = c, style = Stroke(3f * s))
            drawCircle(guide, radius = (95f - 1.5f) * s, center = c, style = Stroke(3f * s))
            // 十字线：290 × 3
            drawRect(guide, topLeft = Offset(c.x - 145f * s, c.y - 1.5f * s), size = Size(290f * s, 3f * s))
            drawRect(guide, topLeft = Offset(c.x - 1.5f * s, c.y - 145f * s), size = Size(3f * s, 290f * s))
            // 中心环：外径 84，线宽 4
            drawCircle(mark, radius = (42f - 2f) * s * ringScale, center = c, style = Stroke(4f * s * ringScale))
            // 气泡：直径 60
            val b = bubble()
            if (b.visible) {
                val (dx, dy) = LevelMath.bubbleOffset(b.x, b.y)
                drawCircle(mark, radius = 30f * s, center = Offset(c.x + dx * s, c.y + dy * s))
            }
        }
        StatusChip(
            text = status,
            // 标签和仪表区反色：没调平是深色块配分类色的字，调平后是分类色底配深字
            containerColor = if (level) category.container else colors.inkFill,
            contentColor = if (level) colors.ink else category.container,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(ChipInset)
                .onSizeChanged { chipSize = it },
        )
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

/** 状态标签离仪表区左上角的距离。 */
private val ChipInset = 18.dp

/** 白色说明卡片：「数据源」加粗在前，后面是说明。 */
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
private fun levelInfoRows() = listOf(
    InfoSheetRow(stringResource(R.string.level_info_what_label), stringResource(R.string.level_info_what)),
    InfoSheetRow(stringResource(R.string.level_info_range_label), stringResource(R.string.level_info_range)),
    InfoSheetRow(stringResource(R.string.level_info_error_label), stringResource(R.string.level_info_error)),
    InfoSheetRow(stringResource(R.string.level_info_failure_label), stringResource(R.string.level_info_failure)),
)

// ── 预览 ──

@Composable
private fun LevelPreviewFrame(state: LevelUiState, bubble: LevelBubble) {
    ToolboxTheme(reducedMotion = true) {
        LevelScreen(state, bubble = { bubble }, onBack = {}, onToggleHold = {}, onZero = {})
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
