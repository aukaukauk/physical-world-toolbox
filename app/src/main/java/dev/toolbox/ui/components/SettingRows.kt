package dev.toolbox.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 一组设置：一张白卡片，里面一行一项（[SwitchRow]、[LinkRow]、[ValueRow]）。 */
@Composable
fun SettingGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)
            .padding(vertical = 6.dp),
        content = content,
    )
}

/** 一组设置上面的小标题，和卡片里的字左对齐。 */
@Composable
fun SettingGroupLabel(text: String, modifier: Modifier = Modifier) =
    SectionLabel(text, modifier.padding(start = RowPadding, top = 4.dp))

/** 带开关的一行，整行可点。读屏念成「名称，说明，开关，已开启」。 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
) {
    ToggleHaptic(checked, "SwitchRow")
    val interaction = remember { MutableInteractionSource() }
    SettingRow(
        title = title,
        note = note,
        modifier = modifier.toggleable(
            value = checked,
            interactionSource = interaction,
            indication = PressScaleIndication,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    ) { SwitchMark(checked, onCheckedChange, interaction) }
}

/** 点进另一页的一行，右边是现在的值 [value] 和箭头。[valueDescription] 是读屏念的值，不传就念 [value]。 */
@Composable
fun LinkRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    value: String? = null,
    valueDescription: String? = null,
    numeric: Boolean = false,
) = SettingRow(title, note, modifier.pressable(onClick = onClick)) {
    if (value != null) RowValue(value, numeric, valueDescription)
    RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
}

/** 菜单里点了就做的一项，没有箭头。[value] 是右边的小字（「移除」）。 */
@Composable
fun MenuRow(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, value: String? = null, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .pressable(enabled = enabled, onClick = onClick)
            .heightIn(min = 50.dp)
            .padding(horizontal = RowPadding),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = ToolboxTheme.typography.cardTitle, color = if (enabled) colors.ink else colors.inkSecondary)
        if (value != null) RowValue(value, numeric = false, description = null)
    }
}

/** 只有名称和值的一行，不能点。 */
@Composable
fun ValueRow(title: String, value: String, modifier: Modifier = Modifier, note: String? = null, numeric: Boolean = false) =
    SettingRow(title, note, modifier.semantics(mergeDescendants = true) { }) { RowValue(value, numeric, null) }

@Composable
private fun RowValue(value: String, numeric: Boolean, description: String?) {
    val typography = ToolboxTheme.typography
    val semantics = if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier
    if (numeric) {
        NumericText(value, style = typography.readingInline, color = ToolboxTheme.colors.inkSecondary, modifier = semantics, autoShrink = false)
    } else {
        Text(
            value,
            style = typography.note.headingLineBreak(),
            color = ToolboxTheme.colors.inkSecondary,
            textAlign = TextAlign.End,
            modifier = semantics.widthIn(max = ValueMaxWidth),
        )
    }
}

/** 一行的骨架：左边名称和说明，右边 [trailing]。[modifier] 放交互，包住整行。右边先排、靠边，名称用剩下的宽度。 */
@Composable
internal fun SettingRow(title: String, note: String?, modifier: Modifier, trailing: @Composable () -> Unit) {
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .padding(horizontal = RowPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = typography.cardTitle.headingLineBreak(), color = colors.ink)
            if (note != null) Text(note, style = typography.note, color = colors.inkSecondary)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { trailing() }
    }
}

/**
 * 开关的图形：圆钮在左是关、在右是开。点击由整行处理；这里只管按住圆钮左右拖：圆钮和底色跟着手指走，松手才切换。
 * [interaction] 是整行的，按下时圆钮略微放大。
 */
@Composable
private fun SwitchMark(checked: Boolean, onCheckedChange: (Boolean) -> Unit, interaction: InteractionSource) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val scope = rememberCoroutineScope()
    val state = remember { SwitchKnob(checked, scope) }
    val end = remember { DragEnd() }
    val onChange by rememberUpdatedState(onCheckedChange)
    val density = LocalDensity.current
    val heading = remember(density) { DragHeading(density) }
    val travel = with(density) { (SwitchWidth - SwitchHeight).toPx() }
    SideEffect {
        state.motion = motion
        state.update(checked)
    }
    LaunchedEffect(interaction) {
        interaction.interactions.collect {
            when (it) {
                is PressInteraction.Press -> state.hold(true)
                is PressInteraction.Release, is PressInteraction.Cancel -> if (!state.dragging) state.hold(false)
            }
        }
    }
    Canvas(
        Modifier
            .size(SwitchWidth, SwitchHeight)
            .draggable(
                state = rememberDraggableState {
                    heading.move(Offset(it, 0f))
                    state.dragBy(it / travel)
                },
                orientation = Orientation.Horizontal,
                interactionSource = end,
                onDragStarted = {
                    heading.start()
                    state.startDrag()
                },
                onDragStopped = { velocity ->
                    if (end.cancelled) {
                        state.cancel()
                    } else {
                        // 急停时测出来的速度可能是反的，照它走会弹回原来那头
                        val target = state.release(if (heading.agrees(Offset(velocity, 0f))) velocity / travel else 0f)
                        if (target != state.checked) onChange(target)
                    }
                },
            ),
    ) {
        val radius = size.height / 2f
        val at = state.position
        drawRoundRect(lerp(colors.switchOff, colors.inkFill, at.coerceIn(0f, 1f)), cornerRadius = CornerRadius(radius))
        val knob = radius - 4.dp.toPx() + 1.5.dp.toPx() * state.held
        drawCircle(colors.card, knob, Offset(radius + at * (size.width - 2 * radius), radius))
    }
}

/** 开关的圆钮：[position] 0 是关、1 是开，拖的时候跟手指，别的时候用弹簧走到 [checked] 那头。 */
@Stable
private class SwitchKnob(initial: Boolean, private val scope: CoroutineScope) {
    private val place = Animatable(if (initial) 1f else 0f)
    private val grip = Animatable(0f)
    private var dragged by mutableFloatStateOf(0f)
    private var gripJob: Job? = null

    var dragging by mutableStateOf(false)
        private set
    var checked = initial
        private set
    var motion = ToolboxMotion(reduced = false)

    val position: Float get() = if (dragging) dragged else place.value
    val held: Float get() = grip.value

    /** 每次组合后调：页面给的值变了才动。松手后正往那头走的，不重新起一段。 */
    fun update(now: Boolean) {
        if (now == checked) return
        checked = now
        if (!dragging && place.targetValue != at(now)) scope.launch { place.animateTo(at(now), motion.control()) }
    }

    fun hold(on: Boolean) {
        gripJob?.cancel()
        gripJob = scope.launch { grip.animateTo(at(on), if (on) motion.pressDown() else motion.control()) }
    }

    fun startDrag() {
        dragged = place.value.coerceIn(0f, 1f)
        dragging = true
        hold(true)
    }

    fun dragBy(delta: Float) {
        dragged = (dragged + delta).coerceIn(0f, 1f)
    }

    /** 松手，返回落在哪头。[velocity] 是每秒走几个来回。页面没接受的话，落位后滑回 [checked]。 */
    fun release(velocity: Float): Boolean {
        val target = SwitchSettle.target(dragged, velocity)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            place.snapTo(dragged)
            dragging = false
            place.animateTo(at(target), motion.control(), initialVelocity = velocity)
            if (checked != target) place.animateTo(at(checked), motion.control())
        }
        hold(false)
        return target
    }

    /** 拖动被系统取消：滑回 [checked]，不切换。 */
    fun cancel() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            place.snapTo(dragged)
            dragging = false
            place.animateTo(at(checked), motion.control())
        }
        hold(false)
    }

    private fun at(on: Boolean) = if (on) 1f else 0f
}

/** 拖着的圆钮松手后落在哪头（纯函数，有单元测试）。 */
internal object SwitchSettle {
    /** 每秒走过这么多个行程就算甩了一下，按方向落。 */
    private const val FLING = 5f

    /** [position] 0 到 1，[velocity] 是每秒几个行程，往右为正。 */
    fun target(position: Float, velocity: Float): Boolean = if (abs(velocity) >= FLING) velocity > 0f else position >= 0.5f
}

private val SwitchWidth = 56.dp
private val SwitchHeight = 34.dp
private val RowPadding = RowInset
private val RowMinHeight = 54.dp

/** 右边的值最宽多少，再长换行，不挤掉左边的名称。 */
private val ValueMaxWidth = 160.dp

@Preview(name = "设置行", widthDp = 373, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "设置行 · 窄屏大字", widthDp = 360, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SettingRowsPreview() {
    ToolboxTheme(reducedMotion = true) {
        var on by remember { mutableStateOf(true) }
        Column(Modifier.padding(ToolboxDimens.ScreenPadding), verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap)) {
            SettingGroupLabel("通用")
            SettingGroup {
                SwitchRow("触感反馈", on, { on = it })
                SwitchRow("缺硬件的工具", false, {}, note = "这台手机用不了")
                LinkRow("首页读数", {}, value = "照度计、水平仪、电池温度")
                LinkRow("显示的工具", {}, value = "50 / 57", numeric = true)
                ValueRow("版本", "0.0.1", numeric = true)
            }
        }
    }
}
