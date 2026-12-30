package dev.toolbox.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * 一列滚轮，从 [first] 到 [last]。
 *
 * @param name 单位（「时」「分」），或者这一位叫什么（「百位」）。读屏也念它。
 * @param showName 数字后面写不写 [name]。
 * @param prefix 写在每个数前面的字：小数那一列写「.」。
 */
class Wheel(@StringRes val name: Int, val last: Int, val showName: Boolean = true, val first: Int = 0, val prefix: String = "")

/**
 * 用滚轮选一个准确的数：时长、张数。卡片用 [PickerCards]（传 [card]），点开是 [WheelSheet]。
 *
 * @param text 卡片上写的现在的值。
 * @param positions 点开时各列停在哪个数。
 * @param accepts 这个数能不能用；不能用时「确定」点不了。
 * @param unlimited 「不限」那个按钮上的字；没有这一项时为 null。
 */
class WheelItem(
    val label: String,
    val text: String,
    val wheels: List<Wheel>,
    val positions: List<Int>,
    val accepts: (List<Int>) -> Boolean,
    val onPick: (List<Int>) -> Unit,
    val unlimited: String? = null,
    val onUnlimited: () -> Unit = {},
) {
    val card: PickerItem get() = PickerItem(label, listOf(text), 0) {}
}

/** 时、分、秒和总秒数互相换算，几位数字和一个数互相换算。 */
object WheelMath {
    const val MAX_HOURS = 99

    /** 拆成时、分、秒；[hours] 为 false 时只有分、秒。 */
    fun split(seconds: Int, hours: Boolean): List<Int> =
        if (hours) listOf(seconds / 3600, seconds / 60 % 60, seconds % 60) else listOf(seconds / 60, seconds % 60)

    /** [split] 的反过程。 */
    fun seconds(parts: List<Int>): Int = parts.fold(0) { sum, part -> sum * 60 + part }

    /** 拆成 [count] 位数字，高位在前。 */
    fun digits(value: Int, count: Int): List<Int> {
        var rest = value
        return List(count) { (rest % 10).also { rest /= 10 } }.asReversed()
    }

    fun number(digits: List<Int>): Int = digits.fold(0) { sum, digit -> sum * 10 + digit }
}

/** 「1 时 30 分」：是 0 的不写。放不下时在两段之间换行，数字和单位不拆开。 */
@Composable
fun durationText(seconds: Int): String {
    val units = listOf(R.string.ui_wheel_hours, R.string.ui_wheel_minutes, R.string.ui_wheel_seconds).map { stringResource(it) }
    val parts = WheelMath.split(seconds, hours = true).zip(units).filter { it.first > 0 }
    return parts.joinToString(" ") { (value, unit) -> "$value\u00A0$unit" }
}

/**
 * 精确到秒的时长。
 *
 * @param seconds 现在的值；null 是不限，这时滚轮停在 [initial]。
 * @param hours 要不要「时」这一列；不要时最长 59 分 59 秒。
 * @param unlimited 不能不限的传 null。
 */
@Composable
fun durationItem(label: String, seconds: Int?, initial: Int, hours: Boolean, onSeconds: (Int?) -> Unit, unlimited: String? = null): WheelItem = WheelItem(
    label = label,
    text = seconds?.let { durationText(it) } ?: unlimited.orEmpty(),
    wheels = buildList {
        if (hours) add(Wheel(R.string.ui_wheel_hours, WheelMath.MAX_HOURS))
        add(Wheel(R.string.ui_wheel_minutes, 59))
        add(Wheel(R.string.ui_wheel_seconds, 59))
    },
    positions = WheelMath.split(seconds ?: initial, hours),
    accepts = { WheelMath.seconds(it) > 0 },
    onPick = { onSeconds(WheelMath.seconds(it)) },
    unlimited = unlimited,
    onUnlimited = { onSeconds(null) },
)

/** 1 到 999 的个数，一位一列。[count] 为 null 是不限，这时滚轮停在 [initial]。 */
@Composable
fun countItem(label: String, count: Int?, initial: Int, onCount: (Int?) -> Unit, unlimited: String): WheelItem = WheelItem(
    label = label,
    text = count?.toString() ?: unlimited,
    wheels = CountDigits,
    positions = WheelMath.digits(count ?: initial, CountDigits.size),
    accepts = { WheelMath.number(it) > 0 },
    onPick = { onCount(WheelMath.number(it)) },
    unlimited = unlimited,
    onUnlimited = { onCount(null) },
)

private val CountDigits =
    listOf(R.string.ui_wheel_hundreds, R.string.ui_wheel_tens, R.string.ui_wheel_ones).map { Wheel(it, last = 9, showName = false) }

/** [WheelItem] 点开的卡片：几列滚轮，按「确定」才算数。[item] 为 null 时收起。放在页面的 overlay 里。 */
@Composable
fun WheelSheet(item: WheelItem?, onDismiss: () -> Unit, accentColor: Color) {
    // 收起的过程中还画着刚才那一项
    val shown = rememberLastNonNull(item) ?: return
    ToolSheet(
        visible = item != null,
        onDismiss = onDismiss,
        accentColor = accentColor,
        title = shown.label,
        closeContentDescription = stringResource(R.string.ui_close),
    ) {
        key(shown.label) {
            val row = with(LocalDensity.current) { RowHeight.toPx() }
            val states = shown.positions.zip(shown.wheels) { at, wheel -> rememberLazyListState(at - wheel.first) }
            val picked by remember(states, row) { derivedStateOf { states.zip(shown.wheels) { state, wheel -> state.nearest(row) + wheel.first } } }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(RowHeight)
                        .background(ToolboxTheme.colors.trackOnInk, ToolboxTheme.shapes.pill),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    shown.wheels.forEachIndexed { i, wheel ->
                        WheelColumn(wheel, states[i], row, if (wheel.showName) Modifier.weight(1f) else Modifier.width(DigitWidth))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                if (shown.unlimited != null) {
                    SheetButton(
                        text = shown.unlimited,
                        onClick = {
                            shown.onUnlimited()
                            onDismiss()
                        },
                        accentColor = accentColor,
                        primary = false,
                        modifier = Modifier.weight(1f),
                    )
                }
                SheetButton(
                    text = stringResource(R.string.ui_wheel_confirm),
                    onClick = {
                        shown.onPick(picked)
                        onDismiss()
                    },
                    accentColor = accentColor,
                    primary = true,
                    modifier = Modifier.weight(1f),
                    enabled = shown.accepts(picked),
                )
            }
        }
    }
}

@Composable
private fun WheelColumn(wheel: Wheel, state: LazyListState, row: Float, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val haptics = LocalToolboxHaptics.current
    val scope = rememberCoroutineScope()
    val name = stringResource(wheel.name)
    val value by remember(state, row, wheel) { derivedStateOf { state.nearest(row) + wheel.first } }
    LaunchedEffect(state, row) {
        snapshotFlow { state.nearest(row) }.drop(1).collect { haptics.perform(HapticKind.STEP, "Wheel") }
    }
    Box(
        modifier.clearAndSetSemantics {
            contentDescription = name
            stateDescription = value.toString()
            progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), wheel.first.toFloat()..wheel.last.toFloat(), steps = wheel.last - wheel.first - 1)
            setProgress { target ->
                scope.launch { state.scrollToItem(target.roundToInt().coerceIn(wheel.first, wheel.last) - wheel.first) }
                true
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        LazyColumn(
            state = state,
            // 上下各空两行：第一个和最后一个也能停在中间
            contentPadding = PaddingValues(vertical = RowHeight * REACH),
            flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
            modifier = Modifier
                .fillMaxWidth()
                .height(RowHeight * (2 * REACH + 1))
                .nestedScroll(KeepScroll)
                // 点上下露出来的数，直接转到它
                .pointerInput(state, row) {
                    detectTapGestures { at ->
                        val target = state.nearest(row) + (at.y / row).toInt() - REACH
                        if (target in 0..wheel.last - wheel.first) scope.launch { state.animateScrollToItem(target) }
                    }
                },
        ) {
            items(wheel.last - wheel.first + 1) { index ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(RowHeight)
                        // 离中间越远越淡、越小；滚动时只重画，不重组
                        .graphicsLayer {
                            val far = abs(index - state.position(row))
                            alpha = fadeAt(far)
                            val scale = 1f - 0.25f * far.coerceAtMost(1f)
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin.Center
                        },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        if (wheel.showName) Modifier.width(NumberWidth) else Modifier.fillMaxWidth(),
                        contentAlignment = if (wheel.showName) Alignment.CenterEnd else Alignment.Center,
                    ) {
                        Text(wheel.prefix + (index + wheel.first), style = typography.readingStat, color = colors.onInk, maxLines = 1, softWrap = false)
                    }
                    if (wheel.showName) Box(Modifier.width(NameWidth))
                }
            }
        }
        if (wheel.showName) {
            Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                Box(Modifier.width(NumberWidth))
                Text(name, Modifier.width(NameWidth).padding(start = 6.dp), style = typography.bodyStrong, color = colors.onInk, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** 停在第几个，带小数。 */
private fun LazyListState.position(row: Float): Float = firstVisibleItemIndex + firstVisibleItemScrollOffset / row

private fun LazyListState.nearest(row: Float): Int = position(row).roundToInt()

private fun fadeAt(far: Float): Float = when {
    far < 1f -> 1f - 0.58f * far
    far < 2f -> 0.42f - 0.24f * (far - 1f)
    else -> 0.18f
}

/** 转到头以后剩下的拖动自己吃掉，不传给卡片：不然往下转到 0 会把整张卡片拖走。 */
private object KeepScroll : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = available
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

/** 中间那个上下各露出几个。 */
private const val REACH = 2
private val RowHeight = 42.dp
private val NumberWidth = 48.dp
private val NameWidth = 32.dp
private val DigitWidth = 72.dp

@Composable
private fun WheelPreview(item: @Composable () -> WheelItem) = ToolboxTheme(reducedMotion = true) {
    val shown = item()
    Box(Modifier.fillMaxSize().background(ToolboxTheme.colors.background)) {
        Column(Modifier.padding(20.dp)) { PickerCards(listOf(shown.card, shown.card), onOpen = {}) }
        WheelSheet(shown, onDismiss = {}, accentColor = Category.DEVICE.color.container)
    }
}

@Preview(name = "滚轮 · 时长", widthDp = 390, heightDp = 640)
@Composable
private fun WheelDurationPreview() = WheelPreview { durationItem("录制时长", 45_296, 3600, hours = true, onSeconds = {}, unlimited = "不限") }

@Preview(name = "滚轮 · 张数", widthDp = 390, heightDp = 640)
@Composable
private fun WheelCountPreview() = WheelPreview { countItem("张数", 75, 30, {}, "不限") }

@Preview(name = "滚轮 · 不能用的 0", widthDp = 360, heightDp = 640, fontScale = 1.3f)
@Composable
private fun WheelZeroPreview() = WheelPreview { durationItem("间隔", 0, 5, hours = false, onSeconds = {}) }

@Preview(name = "滚轮 · 带小数", widthDp = 390, heightDp = 640)
@Composable
private fun WheelDecimalPreview() = WheelPreview {
    val wheels = listOf(
        Wheel(R.string.ui_wheel_hundreds, first = 900, last = 1100, showName = false),
        Wheel(R.string.ui_wheel_tens, last = 9, showName = false, prefix = "."),
    )
    WheelItem("海平面气压", "1013.3", wheels, listOf(1013, 3), { true }, {})
}
