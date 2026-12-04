package dev.toolbox.feature.sky

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 卫星天空图入口。签名固定，导航图直接调用。 */
@Composable
fun SkyViewRoute(nav: AppNavigator) {
    val vm = appViewModel {
        SkyViewViewModel(it.sources.gnssStatus, it.sources.location, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才订阅卫星状态：转场里是完整的版式（空天空图、「—」），不在容器变换中间重组
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（卫星状态这时也注销了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_sky_view)
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SkyViewScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawMeasurements = { nav.openDataSource(DataSourceId.GNSS_MEASUREMENTS) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 卫星天空图页面（无状态）。
 *
 * 录制的是每秒的摘要（颗数、C/N0、各星座颗数、水平精度），不是 RINEX 观测文件；原始观测量在数据源页看。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。没有卫星定位硬件、没有权限时不能开始。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun SkyViewScreen(
    state: SkyViewUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawMeasurements: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    ToolScaffold(
        title = stringResource(R.string.tool_sky_view),
        onBack = onBack,
        backContentDescription = stringResource(R.string.sky_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sky_show_info),
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = state.gnssPresent && permission.isReady,
                // 打开「GNSS 原始观测量」数据源页
                secondary = { SecondaryActionButton(stringResource(R.string.sky_raw), onClick = onRawMeasurements) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.sky_info_title),
                closeContentDescription = stringResource(R.string.sky_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.sky_info_what_label), stringResource(R.string.sky_info_what)),
                    InfoSheetRow(stringResource(R.string.sky_info_range_label), stringResource(R.string.sky_info_range)),
                    InfoSheetRow(stringResource(R.string.sky_info_error_label), stringResource(R.string.sky_info_error)),
                    InfoSheetRow(stringResource(R.string.sky_info_fail_label), stringResource(R.string.sky_info_fail)),
                ),
            )
        },
    ) {
        // 没有硬件 / 权限提示 / 天空图之间换：旧的淡出、新的淡入，高度平滑过渡；只按种类换，每秒的读数不触发
        val panel = when {
            !state.gnssPresent -> SkyPanel.NoGnss
            !permission.isReady -> SkyPanel.Prompt(permission)
            else -> SkyPanel.Sky
        }
        PanelSwap(target = panel, key = { it::class }) { shown ->
            when (shown) {
                // 本机没有卫星定位硬件：只说明这一点，不给申请权限的按钮
                SkyPanel.NoGnss -> NoGnssPanel()
                is SkyPanel.Prompt -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.sky_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                SkyPanel.Sky -> SkyContent(state)
            }
        }
    }
}

/** 主读数区放什么。权限提示带着当时的权限状态：淡出的那一份照旧画淡出前的样子。 */
private sealed interface SkyPanel {
    data object NoGnss : SkyPanel
    data class Prompt(val permission: PermissionUiState) : SkyPanel
    data object Sky : SkyPanel
}

/** 有权限时的内容：天空图、图例、三个读数、信噪比柱状图。 */
@Composable
private fun SkyContent(state: SkyViewUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap)) {
        // 图例在第一批卫星到来时插进来：和天空图放在一起，连同间距一起展开
        Column {
            SkyPlot(state)
            val motion = ToolboxTheme.motion
            // 收起的过程中图例已经是空的：接着显示收起前的那一份（不是状态，图例一变这里本来就会重组）
            val lastLegend = remember { arrayOf(state.legend) }
            if (state.legend.isNotEmpty()) lastLegend[0] = state.legend
            AnimatedVisibility(
                visible = state.legend.isNotEmpty(),
                enter = motion.expandEnter(),
                exit = motion.collapseExit(),
            ) {
                Box(Modifier.padding(top = ToolboxDimens.SectionGap)) { Legend(lastLegend[0]) }
            }
        }
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.sky_used),
                if (state.received) state.usedCount.toString() else missing,
                dark = true,
            )
            ReadingCard(stringResource(R.string.sky_visible), if (state.received) state.visibleCount.toString() else missing)
            ReadingCard(
                stringResource(R.string.sky_accuracy),
                state.accuracyMeters?.let { stringResource(R.string.sky_accuracy_value, formatAccuracy(it)) } ?: missing,
            )
        }
        Cn0Card(state)
    }
}

/**
 * 主读数区换一种内容（没有硬件 / 权限提示 / 天空图）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，每秒的读数不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> PanelSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "sky-panel",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
 * 尺寸用 layoutChange 过渡、过渡中按当前尺寸裁切。[ToolboxMotion.contentSwap] 是先淡出再淡入，同色的大色块中间会闪一下页面底色。
 * 「减少动态效果」时和 contentSwap 一样瞬间换。私有规格，建议收进 Motion.kt。
 */
private fun ToolboxMotion.swapOver(): ContentTransform =
    if (reduced) {
        contentSwap()
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }

/** 本机没有卫星定位硬件时，主读数区的说明。 */
@Composable
private fun NoGnssPanel() {
    InstrumentPanel(containerColor = Category.POSITION.color.container) {
        Text(
            text = stringResource(R.string.sky_no_gnss),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 水平精度：10 m 以下一位小数，以上取整。 */
internal fun formatAccuracy(meters: Float): String =
    if (meters < 10f) String.format(Locale.ROOT, "%.1f", meters) else meters.roundToInt().toString()

/**
 * 天空图：圆心是头顶，外圈是地平线，内圈是仰角 60° 和 30°，北在上方。
 * 比例照原型：350 的正方形里，地平线圆半径 150。
 */
@Composable
private fun SkyPlot(state: SkyViewUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val description = stringResource(R.string.sky_plot_description, state.visibleCount, state.usedCount)
    // 三角、六边形的卫星图形共用一个 Path，每次画之前清空，不在绘制里逐颗新建
    val markerPath = remember { Path() }
    InstrumentStage(
        containerColor = category.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val horizon = size.minDimension * HORIZON_FRACTION
            val stroke = 3.dp.toPx()
            for (el in floatArrayOf(0f, 30f, 60f)) {
                drawCircle(colors.guide, radius = SkyMath.ringRadius(el) * horizon - stroke / 2, center = c, style = Stroke(stroke))
            }
            drawRect(colors.guide, Offset(c.x - horizon, c.y - stroke / 2), Size(horizon * 2, stroke))
            drawRect(colors.guide, Offset(c.x - stroke / 2, c.y - horizon), Size(stroke, horizon * 2))
            for (sat in state.satellites) {
                if (!sat.hasPosition) continue
                val (x, y) = SkyMath.polar(sat.azimuthDegrees, sat.elevationDegrees)
                drawSatelliteMarker(
                    constellation = sat.constellation,
                    center = Offset(c.x + x * horizon, c.y + y * horizon),
                    diameter = SkyMath.markerDiameterDp(sat.cn0DbHz).dp.toPx(),
                    color = colors.ink,
                    alpha = if (sat.usedInFix) 1f else UNUSED_ALPHA,
                    path = markerPath,
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val horizon = maxWidth * HORIZON_FRACTION
            Text(
                text = stringResource(R.string.sky_north),
                style = typography.bodyStrong.copy(fontWeight = FontWeight.ExtraBold),
                color = colors.ink,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 4.dp),
            )
            // 环的标注在竖线右边、紧贴环线内侧，和原型一样
            val labelStyle = typography.numericAxis.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold)
            for ((el, label) in listOf(60f to R.string.sky_ring_60, 30f to R.string.sky_ring_30)) {
                NumericText(
                    text = stringResource(label),
                    style = labelStyle,
                    color = category.onContainerSecondary,
                    autoShrink = false,
                    modifier = Modifier.offset(
                        x = maxWidth / 2 + 5.dp,
                        y = maxHeight / 2 - horizon * SkyMath.ringRadius(el) + 3.dp,
                    ),
                )
            }
            // 没收到卫星时说明在搜索；有卫星但系统还没给出方位（冷启动时常见）时说明为什么图上少了
            val unplaced = state.satellites.count { !it.hasPosition }
            val chip = when {
                state.searching -> stringResource(R.string.sky_searching)
                unplaced > 0 -> pluralStringResource(R.plurals.sky_no_position, unplaced, unplaced)
                else -> null
            }
            // 盖在图上、不占版面：只淡入淡出；淡出的过程中接着显示消失前的那一句
            val lastChip = remember { arrayOfNulls<String>(1) }
            if (chip != null) lastChip[0] = chip
            val motion = ToolboxTheme.motion
            AnimatedVisibility(
                visible = chip != null,
                enter = fadeIn(motion.itemFade()),
                exit = fadeOut(motion.itemFade()),
                modifier = Modifier.align(Alignment.BottomStart),
            ) {
                StatusChip(
                    text = lastChip[0].orEmpty(),
                    modifier = Modifier.padding(18.dp),
                )
            }
        }
    }
}

/** 地平线圆半径占正方形边长的比例（原型 150 / 350）。 */
private const val HORIZON_FRACTION = 150f / 350f

/** 没参与定位的卫星的透明度（原型 0.35）。 */
private const val UNUSED_ALPHA = 0.35f

/**
 * 按星座画一个图形，[center] 是中心，[diameter] 是外接尺寸：
 * GPS 圆、北斗圆角方块、Galileo 菱形（方块转 45°）、GLONASS 三角、其他六边形。
 * [path] 是三角、六边形用的 Path，画之前会清空；逐帧、逐颗画时传一个复用的进来。
 */
internal fun DrawScope.drawSatelliteMarker(
    constellation: Constellation,
    center: Offset,
    diameter: Float,
    color: Color,
    alpha: Float = 1f,
    path: Path? = null,
) {
    val r = diameter / 2
    val corner = CornerRadius(minOf(3.dp.toPx(), r / 2))
    when (constellation) {
        Constellation.GPS -> drawCircle(color, r, center, alpha)
        Constellation.BEIDOU ->
            drawRoundRect(color, Offset(center.x - r, center.y - r), Size(diameter, diameter), corner, alpha = alpha)
        Constellation.GALILEO -> rotate(45f, center) {
            drawRoundRect(color, Offset(center.x - r, center.y - r), Size(diameter, diameter), corner, alpha = alpha)
        }
        Constellation.GLONASS -> {
            val shape = (path?.apply { rewind() } ?: Path()).apply {
                moveTo(center.x, center.y - r)
                lineTo(center.x + r, center.y + r)
                lineTo(center.x - r, center.y + r)
                close()
            }
            drawPath(shape, color, alpha)
        }
        Constellation.OTHER -> {
            val shape = (path?.apply { rewind() } ?: Path()).apply {
                for (i in 0 until 6) {
                    val a = PI / 3 * i - PI / 2
                    val x = center.x + r * cos(a).toFloat()
                    val y = center.y + r * sin(a).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(shape, color, alpha)
        }
    }
}

/** 图例：只列当前可见的星座，后面跟颗数。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(legend: List<Pair<Constellation, Int>>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        for ((constellation, count) in legend) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.semantics(mergeDescendants = true) { },
            ) {
                Canvas(Modifier.size(13.dp)) {
                    drawSatelliteMarker(constellation, center, LEGEND_MARKER_DP.getValue(constellation).dp.toPx(), colors.ink)
                }
                Text(stringResource(constellationName(constellation)), style = typography.chip, color = colors.ink)
                NumericText(
                    text = count.toString(),
                    style = typography.numericCaption.copy(fontWeight = FontWeight.Bold),
                    color = colors.ink,
                )
            }
        }
    }
}

/** 图例里的图形尺寸，照原型（菱形转 45° 后看起来更大，所以小一点）。 */
private val LEGEND_MARKER_DP = mapOf(
    Constellation.GPS to 12f,
    Constellation.BEIDOU to 11f,
    Constellation.GALILEO to 9f,
    Constellation.GLONASS to 12f,
    Constellation.OTHER to 13f,
)

private fun constellationName(c: Constellation): Int = when (c) {
    Constellation.GPS -> R.string.sky_gps
    Constellation.BEIDOU -> R.string.sky_beidou
    Constellation.GALILEO -> R.string.sky_galileo
    Constellation.GLONASS -> R.string.sky_glonass
    Constellation.OTHER -> R.string.sky_other
}

/** 信噪比柱状图：从强到弱，浅色是没参与定位的，标出最强的一颗。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Cn0Card(state: SkyViewUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val best = state.strongestCn0?.roundToInt()?.toString()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.sky_cn0_title), style = typography.cardTitle, color = colors.ink)
            if (best != null) {
                NumericText(
                    text = stringResource(R.string.sky_cn0_caption, best),
                    style = typography.numericCaption,
                    color = colors.inkSecondary,
                )
            }
        }
        if (state.bars.isEmpty()) {
            Text(
                text = stringResource(R.string.sky_cn0_empty),
                style = typography.note,
                color = colors.inkSecondary,
                modifier = Modifier.heightIn(min = 70.dp),
            )
        } else {
            val description = stringResource(R.string.sky_cn0_description, state.bars.size, best.orEmpty())
            Cn0Bars(
                bars = state.bars,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(70.dp)
                    .semantics { contentDescription = description },
            )
        }
    }
}

@Composable
private fun Cn0Bars(bars: List<Satellite>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val path = remember { Path() }
    Canvas(modifier) {
        // 至少按 18 个位置排（原型的数量），卫星少时柱子不会变成宽块，靠左排列
        val n = maxOf(bars.size, MIN_BAR_SLOTS)
        // 卫星多时柱子间距跟着缩小，保证柱子至少约 3 dp 宽
        val gap = minOf(5.dp.toPx(), ((size.width - n * 3.dp.toPx()) / (n - 1).coerceAtLeast(1)).coerceAtLeast(1.dp.toPx()))
        val w = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
        val top = CornerRadius(minOf(4.dp.toPx(), w / 2))
        val bottom = CornerRadius(minOf(2.dp.toPx(), w / 2))
        bars.forEachIndexed { i, sat ->
            val h = SkyMath.cn0BarFraction(sat.cn0DbHz) * size.height
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            drawPath(path, if (sat.usedInFix) colors.ink else colors.barInactive)
        }
    }
}

private const val MIN_BAR_SLOTS = 18

// ---- 预览 ----

private val ready = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun SkyPreview(
    state: SkyViewUiState,
    permission: PermissionUiState = ready,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        SkyViewScreen(state, permission, {}, {}, {}, {}, recording = recording)
    }
}

@Preview(name = "天空图 · 室外 21 颗", widthDp = 390, heightDp = 844)
@Composable
private fun SkyBusyPreview() = SkyPreview(sampleSkyState())

@Preview(name = "天空图 · 搜索中", widthDp = 390, heightDp = 844)
@Composable
private fun SkySearchingPreview() = SkyPreview(SkyViewUiState(received = true))

@Preview(name = "天空图 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SkyNotRequestedPreview() = SkyPreview(
    SkyViewUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "天空图 · 只有大致位置", widthDp = 390, heightDp = 844)
@Composable
private fun SkyApproximatePreview() = SkyPreview(
    SkyViewUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.ApproximateOnly(canUpgrade = true)),
)

@Preview(name = "天空图 · 定位关闭", widthDp = 390, heightDp = 844)
@Composable
private fun SkyLocationOffPreview() = SkyPreview(
    SkyViewUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted, locationEnabled = false),
)

@Preview(name = "天空图 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun SkyNoGnssPreview() = SkyPreview(SkyViewUiState(gnssPresent = false))

@Preview(name = "天空图 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun SkyNarrowPreview() =
    SkyPreview(sampleSkyState(), recording = RecorderState.Recording("p", 61_000_000_000, 61, 6_144))
