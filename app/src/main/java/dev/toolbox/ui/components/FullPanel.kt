package dev.toolbox.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import dev.toolbox.R
import dev.toolbox.ui.theme.FrameMotion
import dev.toolbox.ui.theme.FrameShare
import dev.toolbox.ui.theme.PageMotion
import dev.toolbox.ui.theme.PageTransitionCount
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.clipRounded
import dev.toolbox.ui.theme.frameCorner
import dev.toolbox.ui.theme.screenCorner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/*
 * 主读数区点开成全屏，各页同一套。
 *
 * 点主读数区，它从原来的位置长大、铺满屏幕，里面换成横过来的大图（[sideways]），点任意处或按返回缩回原位。
 * 随时能打断：长到一半点一下就缩回，缩到一半再点面板就接着长大，都从当时的位置和速度走；收回途中下面的页面已经能点。
 * 不加按钮，也不写提示。不转 Activity，所以正在测的、正在录的都不会断。
 *
 * 用法：[rememberFullPanel] 记住开没开；主读数区加 [opensFull]；`ToolScaffold` 的 `overlay` 里放 [FullPanelLayer]，
 * 里面用 [FullContent] 排内容。大图里不需要、下面又还在的那一份用 [FullPanel.still] 拿数据，被盖住时就不白画。
 *
 * 过程中动的只有绘制：一个圆角矩形从面板的框走到整屏，和卡片展开成页面同一套弹簧（`ui/theme/Transitions.kt`），下面那页也一样退后；面板原来的内容录成一张图先淡出，横着的内容再淡入。
 */

/** 面板长到哪了：位置、宽、形状各走了几成，0 是原来的框，1 是整屏。 */
internal class PanelMotion(open: Boolean) :
    FrameMotion<FrameShare, AnimationVector4D>(if (open) FrameShare.Full else FrameShare.Closed, FrameShare.Vector) {
    var moving: Boolean by mutableStateOf(false)
        private set

    /** 整块长到几成。面板本来就和屏幕差不多宽，主要是在变高，所以看形状。 */
    val grown: Float get() = value.shape.coerceIn(0f, 1f)

    suspend fun run(open: Boolean, spec: FiniteAnimationSpec<FrameShare>, trace: String? = null) {
        moving = true
        moveTo(if (open) FrameShare.Full else FrameShare.Closed, spec, trace)
        // 中途换了方向的话走不到这里，由接着走的那一段来收
        moving = false
    }
}

/**
 * 全屏下面的那一页：面板长大时退后一点，缩回时慢慢回来。[ToolScaffold] 自带；不用它的页面自己建一个，页面加 [recedes]，全屏那一层外面提供 [LocalPanelBackdrop]。
 */
@Stable
internal class PanelBackdrop {
    /** 退后了多远，0 到 1。全屏那一层第一次打开时才有。 */
    var depth: PanelDepth? by mutableStateOf(null)
}

/** 退后多远，自己一根弹簧。 */
internal class PanelDepth(open: Boolean) : FrameMotion<Float, AnimationVector1D>(if (open) 1f else 0f, Float.VectorConverter) {
    var moving: Boolean by mutableStateOf(false)
        private set

    suspend fun run(open: Boolean, spec: FiniteAnimationSpec<Float>) {
        moving = true
        moveTo(if (open) 1f else 0f, spec)
        moving = false
    }
}

internal val LocalPanelBackdrop = staticCompositionLocalOf<PanelBackdrop?> { null }

/** 跟着 [backdrop] 退后的一页。在动时先画成一张图再缩，不然每一帧都要按新的大小重画一遍字。 */
internal fun Modifier.recedes(backdrop: PanelBackdrop): Modifier = graphicsLayer {
    val depth = backdrop.depth ?: return@graphicsLayer
    val scale = 1f - PageMotion.Recede * depth.value
    scaleX = scale
    scaleY = scale
    compositingStrategy = if (depth.moving) CompositingStrategy.Offscreen else CompositingStrategy.Auto
}

/** 一块面板的全屏：开没开、长到哪了。 */
@Stable
class FullPanel internal constructor(private val isOpen: () -> Boolean, private val setOpen: (Boolean) -> Unit) {
    internal val wanted: Boolean get() = isOpen()

    /** 长到哪了。全屏那一层第一次组合时才有。 */
    internal var progress: PanelMotion? by mutableStateOf(null)

    /** 全屏那一层在不在。它不在时面板照常画自己。 */
    internal val visible: Boolean by derivedStateOf { progress?.let { target || it.moving || it.grown > 0f } == true }

    /** 全屏那一层现在想开着：[wanted]，并且面板上有读数。 */
    internal var target: Boolean by mutableStateOf(false)

    /** 整个盖住了，不在动。 */
    val covered: Boolean by derivedStateOf { target && progress?.let { it.value.isFull && !it.moving } == true }

    /** 页面上的那块面板。 */
    internal var source: FullPanelSource? = null

    /** 面板不见了（出错、权限被收回）时，按它最后的位置收。 */
    internal var lastFrame: Rect? = null

    /** 长到几成，0..1，在绘制阶段读。 */
    val grown: Float get() = progress?.grown ?: 0f

    /** 框的正中走到了几成：收回时比 [grown] 慢半拍，落位时会冲过头一点点（小于 0）。在绘制阶段读。 */
    val moved: Float get() = progress?.value?.place ?: 0f

    /** 整个铺满了。在绘制阶段读。 */
    val isFull: Boolean get() = progress?.value?.isFull == true

    /** 此刻的框，坐标是 [layer] 的，[full] 是铺满时多大。在绘制阶段读。 */
    fun frame(layer: LayoutCoordinates?, full: Size): Rect =
        (progress?.value ?: FrameShare.Closed).between(from(layer, full), Rect(Offset.Zero, full))

    /** 屏幕自己的圆角（px），直角或不知道时为 0。 */
    internal var screenCorner = 0f

    /** 此刻那个框的圆角（px），[frame] 是此刻的框多大。在绘制阶段读。 */
    fun radius(density: Density, layer: LayoutCoordinates?, frame: Size, full: Size): Float {
        val panel = source?.radius(from(layer, full).size) ?: 0f
        return PanelGrow.radius(panel, screenCorner, grown, frame, full, with(density) { CornerRamp.toPx() })
    }

    fun open() = setOpen(true)

    fun close() = setOpen(false)
}

/** [initial] 只给预览用：一开始就是全屏。旋转、进程重建后还是原来的样子。 */
@Composable
fun rememberFullPanel(vararg keys: Any?, initial: Boolean = false): FullPanel {
    val open = rememberSaveable(*keys) { mutableStateOf(initial) }
    return remember(open) { FullPanel({ open.value }, { open.value = it }) }
}

/** 开没开由页面的状态决定（开始闪了、点了「展示」），这里只跟着：[open] 是现在该不该开着，要开、要关时调 [onChange]。 */
@Composable
fun rememberFullPanel(open: Boolean, onChange: (Boolean) -> Unit): FullPanel {
    val wanted = rememberUpdatedState(open)
    val change = rememberUpdatedState(onChange)
    return remember { FullPanel({ wanted.value }, { change.value(it) }) }
}

/** 数据：整个被全屏盖住时停在最后一份，不跟着更新；一开始收回就接上最新的。给页面上那块面板用。 */
@Composable
fun <T> FullPanel.still(source: State<T>): State<T> = remember(this, source) { StillState(source) { covered } }

/** 同上。 */
@Composable
fun <T> FullPanel.still(source: StateFlow<T>): StateFlow<T> =
    if (covered) remember(source) { MutableStateFlow(source.value) } else source

private class StillState<T>(private val source: State<T>, private val hold: () -> Boolean) : State<T> {
    private var last: T = Snapshot.withoutReadObservation { source.value }

    override val value: T
        get() {
            if (!hold()) last = source.value
            return last
        }
}

/**
 * 点这块面板打开全屏。放在面板修饰符链的最前面，连底色和圆角一起参与变换。
 *
 * @param shape 面板的形状，全屏的框从它的圆角开始变。
 * @param color 面板的底色。
 * @param enabled 面板上有能放大的东西；没有时点了没反应。
 */
@Composable
fun Modifier.opensFull(panel: FullPanel, shape: Shape, color: Color, enabled: Boolean = true): Modifier =
    this
        .fullPanelSource(panel, shape, color)
        .pressable(enabled, onClickLabel = stringResource(R.string.ui_full_open), onClick = panel::open)

/** 同 [opensFull]，但点击由面板里面的东西自己处理（图表按住要能读数）。 */
internal fun Modifier.fullPanelSource(panel: FullPanel, shape: Shape, color: Color): Modifier =
    this then FullPanelElement(panel, shape, color)

private data class FullPanelElement(
    private val panel: FullPanel,
    private val shape: Shape,
    private val color: Color,
) : ModifierNodeElement<FullPanelSource>() {
    override fun create() = FullPanelSource(panel, shape, color)

    override fun update(node: FullPanelSource) = node.update(panel, shape, color)

    override fun InspectorInfo.inspectableProperties() {
        name = "fullPanelSource"
    }
}

/** 登记面板在哪；全屏那一层在时自己不画，长大、缩小的途中录成图交给它画。 */
internal class FullPanelSource(private var panel: FullPanel, private var shape: Shape, color: Color) :
    Modifier.Node(),
    DrawModifierNode,
    LayoutAwareModifierNode {

    var color: Color = color
        private set
    val smoothing: Float get() = (shape as? SmoothCornerShape)?.smoothing ?: 0f
    var picture: GraphicsLayer? = null
        private set
    private var coordinates: LayoutCoordinates? = null

    override fun onAttach() {
        panel.source = this
    }

    override fun onDetach() {
        if (panel.source === this) panel.source = null
        coordinates = null
        release()
    }

    fun update(panel: FullPanel, shape: Shape, color: Color) {
        if (panel !== this.panel) {
            if (this.panel.source === this) this.panel.source = null
            this.panel = panel
            panel.source = this
        }
        this.shape = shape
        this.color = color
        invalidateDraw()
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    /** 在全屏那一层的坐标里，面板的框。 */
    fun frameIn(layer: LayoutCoordinates): Rect? =
        coordinates?.takeIf { it.isAttached && layer.isAttached }?.let { layer.localBoundingBoxOf(it, clipBounds = false) }

    fun radius(size: Size): Float = (shape as? CornerBasedShape)?.topStart?.toPx(size, requireDensity()) ?: 0f

    private fun release() {
        picture?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        picture = null
    }

    override fun ContentDrawScope.draw() {
        if (!panel.visible) {
            release()
            drawContent()
        } else if (!panel.covered) {
            val target = picture ?: requireGraphicsContext().createGraphicsLayer().also { picture = it }
            target.record { this@draw.drawContent() }
        }
    }
}

/** 长大、缩小的途中各样东西在哪、多浓。[progress] 0 是面板原来的样子，1 是全屏。纯函数，单元测试覆盖。 */
internal object PanelGrow {
    private const val PANEL_GONE = 0.35f
    private const val CONTENT_FROM = 0.3f
    private const val CONTENT_FULL = 0.75f

    /** 面板原来的内容还剩多浓：先淡掉。 */
    fun panelAlpha(progress: Float): Float = (1f - progress / PANEL_GONE).coerceIn(0f, 1f)

    /** 横着的内容多浓：面板的内容快没了才开始出现。 */
    fun contentAlpha(progress: Float): Float = ((progress - CONTENT_FROM) / (CONTENT_FULL - CONTENT_FROM)).coerceIn(0f, 1f)

    /** 圆角从面板的变到屏幕自己的（[screen]，直角或不知道时为 0），规则见 [frameCorner]。[ramp] 是屏幕是直角时开始变直的地方。 */
    fun radius(panelRadius: Float, screen: Float, progress: Float, frame: Size, full: Size, ramp: Float): Float =
        frameCorner(panelRadius, screen, progress, maxOf(full.width - frame.width, full.height - frame.height, 0f), ramp)

    /** 横着的内容缩到框里放得下整个，不被框切掉一截；铺满时是原大。 */
    fun contentScale(frame: Size, full: Size): Float =
        if (full.width <= 0f || full.height <= 0f) 1f else minOf(frame.width / full.width, frame.height / full.height).coerceIn(0f, 1f)
}

private val CornerRamp = 64.dp

/**
 * 全屏那一层，放在 `ToolScaffold` 的 `overlay` 里。没打开时什么也不组合。打开时隐藏系统栏、收起键盘。
 *
 * @param container 铺满以后的底色，一般和面板一样是分类色。
 * @param available 面板上有读数。变成 false（出错、没有权限）时自己收回去，错误在页面上处理。
 * @param keepScreenOn 看着时保持亮屏。已经停住、或者页面自己管着的传 false。
 * @param tapToClose 点任意处收回。里面有东西要点、要按住的传 false，由它自己给返回按钮。
 * @param carried 里面的东西自己从面板上走过来（按 [FullPanel.grown] 画），不缩放，也不淡入淡出；面板原来的内容不留淡出的影子，
 *   面板上的那一份这时也别再画。
 */
@Composable
fun FullPanelLayer(
    panel: FullPanel,
    container: Color,
    available: Boolean = true,
    keepScreenOn: Boolean = true,
    tapToClose: Boolean = true,
    carried: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val open = panel.wanted && available
    val progress = remember(panel) {
        // 重建后还开着、或者预览里一开始就开着的，直接就是全屏
        PanelMotion(open).also {
            panel.target = open
            panel.progress = it
        }
    }
    val motion = ToolboxTheme.motion
    val depth = remember(panel) { PanelDepth(open) }
    val backdrop = LocalPanelBackdrop.current
    DisposableEffect(backdrop, depth) {
        backdrop?.depth = depth
        onDispose { if (backdrop?.depth === depth) backdrop.depth = null }
    }
    val view = LocalView.current
    val corner = remember(view, open) { view.screenCorner() }.also { panel.screenCorner = it }
    // 和这次组合一起生效：页面上那块停手、这一层接过去，要在同一帧
    SideEffect { panel.target = open }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(panel, open) {
        if (open) {
            // 点面板、点按钮都不会抢走输入框的焦点，不收的话键盘会留在全屏上面
            focus.clearFocus()
            keyboard?.hide()
        }
        launch { depth.run(open, motion.panelDepth()) }
        PageTransitionCount.begin()
        try {
            progress.run(open, if (open) motion.panelOpen() else motion.panelClose(), trace = "Motion.panel")
        } finally {
            PageTransitionCount.end()
        }
    }
    // 从有读数变成没有才收回；刚重建、读数还没来时等着，来了接着是全屏
    val seen = remember(panel) { booleanArrayOf(false) }
    LaunchedEffect(panel, available) {
        if (available) seen[0] = true else if (seen[0]) panel.close()
    }
    BackHandler(enabled = open, onBack = panel::close)
    ImmersiveMode(open)
    KeepScreenOn(open && keepScreenOn)
    if (!open && !panel.visible) return

    val outline = remember { SmoothRoundRectPath() }
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val close = stringResource(R.string.ui_full_close)
    Box(
        Modifier
            .fillMaxSize()
            .then(
                if (!open) {
                    // 正在收回的只是一张图，点击归下面的页面：点面板就重新长大，点别的也不用等它停稳
                    Modifier.letPointersThrough()
                } else if (tapToClose) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = close,
                        onClick = panel::close,
                    )
                } else {
                    // 下面的页面还在，空白处的点击不能漏下去
                    Modifier.pointerInput(Unit) { detectTapGestures { } }
                },
            )
            .onPlaced { place[0] = it }
            .drawWithContent {
                if (panel.isFull) {
                    drawRect(container)
                    drawContent()
                    return@drawWithContent
                }
                if (!panel.visible) return@drawWithContent
                val source = panel.source
                val from = panel.from(place[0], size)
                val frame = panel.frame(place[0], size)
                val p = progress.grown
                val color = lerp(source?.color ?: container, container, p)
                val radius = panel.radius(this, place[0], frame.size, size)
                val smoothing = (source?.smoothing ?: 0f) * if (corner > 0f) 1f - p else 1f
                drawRect(PageMotion.Veil, alpha = depth.value.coerceIn(0f, 1f))
                translate(frame.left, frame.top) {
                    clipRounded(outline, frame.size, radius, smoothing) { drawRect(color, size = frame.size) }
                }
                // 里面的东西四边都留了白，碰不到圆角，按矩形裁就行
                clipRect(frame.left, frame.top, frame.right, frame.bottom) {
                    val alpha = PanelGrow.panelAlpha(p)
                    source?.picture?.takeIf { alpha > 0f && !carried }?.let { picture ->
                        picture.alpha = alpha
                        // 面板跟着退后的那一页缩小了，录的图还是原大
                        val shrunk = if (picture.size.width > 0) from.width / picture.size.width else 1f
                        withTransform({
                            translate(frame.center.x - from.width / 2f, frame.center.y - from.height / 2f)
                            scale(shrunk, shrunk, Offset.Zero)
                        }) { drawLayer(picture) }
                    }
                    this@drawWithContent.drawContent()
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (!panel.isFull && !carried) {
                        val frame = panel.frame(place[0], size)
                        val scale = PanelGrow.contentScale(frame.size, size)
                        alpha = PanelGrow.contentAlpha(progress.grown)
                        scaleX = scale
                        scaleY = scale
                        translationX = frame.center.x - size.width / 2f
                        translationY = frame.center.y - size.height / 2f
                    }
                },
            content = content,
        )
    }
}

/** 盖在上面，但点击也交给下面的兄弟。没有它的话，里面带手势的内容会把整块屏幕的点击都占住。 */
private fun Modifier.letPointersThrough(): Modifier = this then PointersThroughElement

private data object PointersThroughElement : ModifierNodeElement<PointersThroughNode>() {
    override fun create() = PointersThroughNode()

    override fun update(node: PointersThroughNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "letPointersThrough"
    }
}

private class PointersThroughNode : Modifier.Node(), PointerInputModifierNode {
    override fun sharePointerInputWithSiblings(): Boolean = true

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit

    override fun onCancelPointerInput() = Unit
}

/** 从哪长出来、往哪缩回去：面板现在的框；面板不在了用最后一次的，从来没有过就用屏幕正中的一点。 */
private fun FullPanel.from(layer: LayoutCoordinates?, full: Size): Rect {
    val now = layer?.let { source?.frameIn(it) }
    if (now != null) lastFrame = now
    return now ?: lastFrame ?: Rect(Offset(full.width / 2f, full.height / 2f), 0f)
}

/** 全屏里横着排的一列：让开摄像头开孔，左右留 40、上下留 26。 */
@Composable
fun FullContent(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier
        .fillMaxSize()
        // 这里还是竖着的方向：屏幕的上下是横过来以后的左右
        .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets(left = 26.dp, top = 40.dp, right = 26.dp, bottom = 40.dp)))
        .sideways(),
    content = content,
)

/**
 * 不能横过来的全屏：图形画的是手机真的往哪边歪、往哪边加速，方向要对得上。图形是屏幕正中的一个正方形，数字居中写在它和下沿之间。
 * 水平仪、G 值表、姿态仪同一个位置。
 */
@Composable
fun FullDial(modifier: Modifier = Modifier, below: @Composable BoxScope.() -> Unit, dial: @Composable BoxScope.() -> Unit) = Column(modifier.fillMaxSize()) {
    Spacer(Modifier.weight(1f))
    Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center, content = dial)
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center, content = below)
}

/**
 * 正方形仪表区的内容原样走到屏幕正中，跟着框放大，也不横过来；和 [FullPanelLayer] 的 `carried` 一起用。
 * [content] 和页面上的仪表区一样大，放大只在绘制时做。
 */
@Composable
fun FullStage(panel: FullPanel, content: @Composable BoxScope.() -> Unit) {
    var layer by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.fillMaxSize().onPlaced { layer = it }, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .padding(horizontal = ToolboxDimens.ScreenPadding)
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer {
                    val screen = layer?.size?.toSize() ?: return@graphicsLayer
                    val frame = panel.frame(layer, screen)
                    scaleX = frame.minDimension / size.width
                    scaleY = scaleX
                    translationX = frame.center.x - screen.width / 2f
                    translationY = frame.center.y - screen.height / 2f
                },
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/** 全屏里的大数字，高 [size]。按屏幕的尺寸定，不跟系统字号放大，否则竖直方向放不下。 */
@Composable
fun fullReadingStyle(size: Dp): TextStyle =
    ToolboxTheme.typography.readingHero.copy(fontSize = with(LocalDensity.current) { size.toSp() })

/** 全屏里跟在大数字后面的单位。 */
@Composable
fun fullUnitStyle(): TextStyle = ToolboxTheme.typography.unitLarge.copy(fontSize = with(LocalDensity.current) { 34.dp.toSp() })
