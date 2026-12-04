package dev.toolbox.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 说明卡的一行：左边是项目名，右边是内容。 */
@Immutable
data class InfoSheetRow(val label: String, val text: String)

/**
 * 说明卡：从底部升起的深色卡片，离屏幕边缘 12 dp，圆角 32。
 * 一般四行，小标题由调用方给（[InfoSheetRow.label]），所以测量类和发出类都能用：
 * - 测量类：能测什么 / 范围 / 误差 / 何时失灵；
 * - 发出类（v2 稿的颜色发生器、频闪仪）：能做什么 / 范围 / 注意 / 何时失灵。
 * 这六个小标题在 `strings_ui.xml` 里有现成的（`ui_info_*`），新页面直接用；行数也不限于四行。
 * 项目名和关闭按钮用所属分类色 [accentColor]（七个分类色在 inkFill 底上对比度都 ≥ 4.5:1）。
 *
 * 要放在铺满整屏的容器里（[ToolScaffold] 的 overlay 参数就是这样的位置），它自己处理系统栏避让。
 * 打开时：点卡片外面、按返回键、点关闭按钮、把卡片往下拖都会调用 [onDismiss]；卡片后面的页面不响应点击。
 * 往下拖时卡片跟着手指走，松手时甩得够快或拖过卡片高度的四分之一就关掉，否则弹回原位。
 * 内容太长（大字体）时卡片内部可以滚动，滚到顶以后再往下拖才拖卡片；滚上去的内容在卡片上沿淡出（[scrollEdgeFade]）。
 */
@Composable
fun InfoSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    closeContentDescription: String,
    rows: List<InfoSheetRow>,
    modifier: Modifier = Modifier,
) {
    val motion = ToolboxTheme.motion
    Box(modifier.fillMaxSize()) {
        if (visible) {
            BackHandler(onBack = onDismiss)
            // 卡片外的透明层：点一下关闭，同时挡住后面页面的点击。原型没有遮罩，这里也不加颜色。
            Box(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics { }
                    .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = motion.sheetEnter(),
            exit = motion.sheetExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp),
        ) {
            InfoSheetCard(onDismiss, accentColor, title, closeContentDescription, rows)
        }
    }
}

@Composable
private fun InfoSheetCard(
    onDismiss: () -> Unit,
    accentColor: Color,
    title: String,
    closeContentDescription: String,
    rows: List<InfoSheetRow>,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val scope = rememberCoroutineScope()
    val motion = ToolboxTheme.motion
    val dismissVelocity = with(LocalDensity.current) { DismissVelocity.toPx() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val drag = remember(scope, motion, dismissVelocity) {
        SheetDrag(scope, motion, dismissVelocity) { currentOnDismiss() }
    }
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { drag.height = it.height }
            // 只在绘制阶段读拖动距离：拖的时候不重组
            .graphicsLayer { translationY = drag.offset }
            .clip(ToolboxTheme.shapes.sheet)
            .background(colors.inkFill)
            // 吃掉卡片上的点击，免得落到后面的透明层把卡片关掉
            .pointerInput(Unit) { detectTapGestures { } }
            // 内容能滚时由滚动把拖动转给 drag（滚到顶以后）；内容不用滚时由这里直接拖
            .nestedScroll(drag)
            .draggable(
                state = rememberDraggableState { delta -> drag.dragBy(delta) },
                orientation = Orientation.Vertical,
                onDragStopped = { velocity -> drag.release(velocity) },
            )
            .semantics { paneTitle = title }
            // 内容长到要滚时（大字体），滚上去的内容在卡片上沿渐渐淡进深色底，不是被上沿一刀切；不滚时不画
            .scrollEdgeFade(scroll, colors.inkFill)
            .verticalScroll(scroll)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = typography.sheetTitle.headingLineBreak(),
                color = colors.onInk,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            CircleIconButton(
                icon = ToolboxIcons.Close,
                onClick = onDismiss,
                contentDescription = closeContentDescription,
                containerColor = accentColor,
                contentColor = colors.ink,
                size = 44.dp,
            )
        }
        BoxWithConstraints {
            val labelStyle = typography.body.copy(fontWeight = typography.sheetTitle.fontWeight)
            // 项目名一栏：原型 76 px，按 sp 换算跟着字号变宽；按实际最长的项目名再放宽，保证不折行。
            // 这一栏要超过 30% 才放得下时（窄屏 + 大字体），改成项目名在上、内容在下，内容才有足够的宽度。
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            // 量一次记下来，重组时不再重量（项目名、字号、密度变了才重量）
            val widest = remember(rows, labelStyle, measurer) {
                rows.maxOfOrNull { measurer.measure(it.label, labelStyle, maxLines = 1).size.width } ?: 0
            }
            val labelWidth = with(density) { maxOf(76.sp.toDp(), widest.toDp()) }
            val stacked = labelWidth > maxWidth * 0.3f
            Column(verticalArrangement = Arrangement.spacedBy(if (stacked) 14.dp else 10.dp)) {
                rows.forEach { row ->
                    val label = @Composable {
                        Text(text = row.label, style = labelStyle, color = accentColor, maxLines = 1, softWrap = false)
                    }
                    if (stacked) {
                        Column(
                            modifier = Modifier.semantics(mergeDescendants = true) { },
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            label()
                            Text(text = row.text, style = typography.body, color = colors.onInk)
                        }
                    } else {
                        Row(Modifier.semantics(mergeDescendants = true) { }) {
                            Box(Modifier.width(labelWidth)) { label() }
                            Text(
                                text = row.text,
                                style = typography.body,
                                color = colors.onInk,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 说明卡往下拖：[offset] 跟着手指（只能往下，往上拖到原位为止），松手时按速度和距离决定关掉还是弹回。
 * 同时是卡片内容滚动的 [NestedScrollConnection]：内容滚到顶以后剩下的下拉交给卡片，卡片被拖下去时上推先把卡片推回去。
 */
@Stable
private class SheetDrag(
    private val scope: CoroutineScope,
    private val motion: ToolboxMotion,
    private val dismissVelocity: Float,
    private val onDismiss: () -> Unit,
) : NestedScrollConnection {

    /** 卡片往下移了多少（px）。 */
    var offset by mutableFloatStateOf(0f)
        private set

    /** 卡片高度（px），用来算拖过多少算关掉、关掉时滑多远。 */
    var height = 0

    private var settling: Job? = null

    /** 拖动 [delta]（往下为正），返回实际用掉的部分。 */
    fun dragBy(delta: Float): Float {
        settling?.cancel()
        val next = (offset + delta).coerceAtLeast(0f)
        val used = next - offset
        offset = next
        return used
    }

    /** 松手：甩得够快，或拖过卡片高度的 [DismissFraction] 且没有往回甩，就关掉；否则弹回。 */
    fun release(velocity: Float) {
        if (offset <= 0f) return
        val dismiss = velocity > dismissVelocity || (velocity > -dismissVelocity && offset > height * DismissFraction)
        if (dismiss) onDismiss()
        val target = if (dismiss) height.toFloat() else 0f
        settling?.cancel()
        settling = scope.launch {
            animate(offset, target, initialVelocity = velocity, animationSpec = motion.sheetSettle()) { value, _ ->
                offset = value
            }
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0f && offset > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (offset <= 0f) return Velocity.Zero
        release(available.y)
        return available
    }
}

/** 拖过卡片高度的这个比例，松手就关掉。 */
private const val DismissFraction = 0.25f

/** 往下甩的速度超过这个就关掉，不管拖了多远。 */
private val DismissVelocity = 900.dp

@Preview(name = "说明卡", widthDp = 390, heightDp = 600, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "说明卡 · 窄屏大字", widthDp = 360, heightDp = 800, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun InfoSheetPreview() {
    ToolboxTheme(reducedMotion = true) {
        InfoSheet(
            visible = true,
            onDismiss = {},
            accentColor = ToolboxTheme.categories.sound.container,
            title = "说明卡",
            closeContentDescription = "关闭说明卡",
            rows = listOf(
                InfoSheetRow("能测什么", "麦克风收到的声音强度，以及各频段的分布。"),
                InfoSheetRow("范围", "约 30–90 dB，频率 20 Hz–24 kHz（48 kHz 采样）。"),
                InfoSheetRow("误差", "未校准时只是相对值，不同手机之间不能比较。"),
                InfoSheetRow("何时失灵", "声音太大时麦克风会削波；手指挡住麦克风孔；系统降噪开启时。"),
            ),
        )
    }
}
