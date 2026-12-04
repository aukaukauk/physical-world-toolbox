package dev.toolbox.feature.compass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.PermissionGate
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard

import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** 指南针入口。签名固定，导航图直接调用。 */
@Composable
fun CompassRoute(nav: AppNavigator) {
    val vm = appViewModel { CompassViewModel(it.sources, skyViewSupported = it.hardware.supports(ToolCatalog[ToolId.SKY_VIEW])) }
    // 页面展开完才订阅磁力计和旋转向量：转场里是完整的版式（方向角「—」），不在容器变换中间逐帧重组
    val state by vm.state.collectAsStateWhenSettled()
    // 表盘每个显示帧都转（轨迹每秒换 60 次，帧间按帧时间求值）：只传 State，在绘制阶段读
    val dialTrajectory = vm.dialHeading.collectAsStateWhenSettled()
    val dial = rememberTrajectoryValue { dialTrajectory.value }

    // 定位权限只在点「真北」时才申请，进入页面不申请
    val gate = rememberPermissionGate(AppPermission.LOCATION_APPROXIMATE)
    var awaitingPermission by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 点「真北」后由这里做下一步（申请 / 去设置 / 去打开定位）并等结果
    LaunchedEffect(awaitingPermission) {
        if (!awaitingPermission) return@LaunchedEffect
        if (awaitPermissionOutcome(gate, lifecycle)) vm.useTrueNorth() else vm.onTrueNorthDeclined(gate.state)
        awaitingPermission = false
    }

    CompassScreen(
        state = state,
        dialHeading = { dial.value },
        onBack = nav::back,
        onSelectNorth = { index ->
            when {
                index == 0 -> vm.useMagneticNorth()
                gate.state.isReady -> vm.useTrueNorth()
                !awaitingPermission -> awaitingPermission = true
            }
        },
        onToggleHold = vm::toggleHold,
        onSkyView = { nav.openTool(ToolId.SKY_VIEW) },
    )
}

/**
 * 做「申请定位权限 / 去设置 / 去打开定位」这一步并等结果：返回最终是否可以用定位。
 *
 * - 申请：等权限闸门发出「本次申请结束」（系统返回申请结果），不按计时猜，系统对话框出来得多慢都行。
 * - 去设置 / 去打开定位：没有申请结果可等，按页面离开再回到前台算；回来时闸门已重新检查过状态。
 */
private suspend fun awaitPermissionOutcome(gate: PermissionGate, lifecycle: Lifecycle): Boolean =
    when (gate.state.nextAction) {
        PermissionAction.NONE -> gate.state.isReady
        PermissionAction.REQUEST -> gate.requestAndAwait().isReady
        PermissionAction.OPEN_APP_SETTINGS, PermissionAction.OPEN_LOCATION_SETTINGS -> {
            gate.performNextAction()
            awaitReturnFromSettings(gate, lifecycle)
        }
    }

/**
 * 打开系统设置页后，等用户回来再看能不能用定位。
 * 打开设置页会让页面立刻离开前台；万一没离开（设置页没打开），等一会儿后按当时的状态算，免得按钮一直没反应。
 */
private suspend fun awaitReturnFromSettings(gate: PermissionGate, lifecycle: Lifecycle): Boolean {
    val ready = snapshotFlow { gate.state.isReady }
    val firstEvent = withTimeoutOrNull(SETTINGS_LEAVE_TIMEOUT_MILLIS) {
        merge(
            ready.filter { it }.map { Outcome.READY },
            lifecycle.currentStateFlow.filter { !it.isAtLeast(Lifecycle.State.RESUMED) }.map { Outcome.LEFT },
        ).first()
    }
    return when (firstEvent) {
        Outcome.READY -> true
        null -> gate.state.isReady
        Outcome.LEFT -> {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            withTimeoutOrNull(500) { ready.first { it } } ?: false
        }
    }
}

private enum class Outcome { READY, LEFT }

private const val SETTINGS_LEAVE_TIMEOUT_MILLIS = 3_000L

/**
 * 指南针页面，只收状态。
 *
 * @param dialHeading 表盘角度（显示的方向角），每帧可能都不同；只在绘制阶段调用。
 * @param onSelectNorth 0 = 磁北，1 = 真北。
 */
@Composable
fun CompassScreen(
    state: CompassUiState,
    dialHeading: () -> Float?,
    onBack: () -> Unit,
    onSelectNorth: (Int) -> Unit,
    onToggleHold: () -> Unit,
    onSkyView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    // 读数走到正北（显示 0°）的那一刻轻轻一下；偏开 5° 以上才重新上膛，报出后 0.4 s 内的抖动（马达线圈对磁力计的影响）不算离开
    val northDetector = remember { ArrivalDetector(crossWindow = CompassMath.NORTH_CROSS_WINDOW_DEGREES) }
    ArrivalHaptic(
        detector = northDetector,
        offset = state.heading?.let(CompassMath::northOffset),
        enter = CompassMath.NORTH_ENTER_DEGREES,
        exit = CompassMath.NORTH_EXIT_DEGREES,
        origin = "compass.north",
    )
    ToolScaffold(
        title = stringResource(R.string.tool_compass),
        onBack = onBack,
        backContentDescription = stringResource(R.string.compass_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.compass_show_info),
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.held) R.string.compass_held else R.string.compass_hold),
                        onClick = onToggleHold,
                        active = state.held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.available,
                    )
                },
                secondary = {
                    // 本机没有卫星定位硬件时置灰，不跳到一个永远搜不到卫星的页面
                    SecondaryActionButton(stringResource(R.string.tool_sky_view), onSkyView, enabled = state.skyViewSupported)
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.compass_info_title),
                closeContentDescription = stringResource(R.string.compass_close_info),
                rows = compassInfoRows(state.magRangeMicroTesla),
            )
        },
    ) {
        if (!state.available) {
            NoteCard(
                label = null,
                text = stringResource(
                    if (!state.magnetometerPresent) R.string.compass_no_sensor else R.string.compass_no_orientation_sensor,
                ),
            )
            return@ToolScaffold
        }
        // 磁干扰提示插在仪表区下面：展开、收起时把下面的内容平滑地顶开、收回（判定带回差，见 CompassMath.interference）
        Column {
            CompassStage(heading = state.heading, dialHeading = dialHeading)
            ExpandingBelow(visible = state.interference) {
                StatusChip(stringResource(R.string.compass_interference), tone = ChipTone.Alert)
            }
        }
        // 真北没能启用的原因、正在定位：六秒后自动收起
        Column {
            SegmentedToggle(
                labels = listOf(stringResource(R.string.compass_magnetic_north), stringResource(R.string.compass_true_north)),
                selectedIndex = if (state.trueNorthSelected) 1 else 0,
                onSelect = onSelectNorth,
            )
            // 收起的过程中提示已经是 null：接着显示收起前的那一句（不是状态，提示一变这里本来就会重组）
            val lastNotice = remember { arrayOfNulls<CompassNotice>(1) }
            state.notice?.let { lastNotice[0] = it }
            ExpandingBelow(visible = state.notice != null) {
                lastNotice[0]?.let { notice ->
                    Text(
                        text = stringResource(noticeText(notice)),
                        style = ToolboxTheme.typography.note,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.compass_field),
                value = state.fieldMicroTesla?.let(CompassMath::formatField) ?: missing,
                dark = true,
            )
            state.declination?.let {
                ReadingCard(stringResource(R.string.compass_declination), CompassMath.formatDeclination(it))
            }
            ReadingCard(
                label = stringResource(R.string.compass_calibration),
                value = state.accuracy?.let { stringResource(calibrationText(it)) } ?: missing,
                numeric = false,
            )
        }
        val source = stringResource(
            if (state.headingSource == HeadingSource.ROTATION_VECTOR) {
                R.string.compass_source_rotation_vector
            } else {
                R.string.compass_source_fallback
            },
        )
        val extra = buildString {
            state.declination?.let { append(stringResource(R.string.compass_source_true_north, CompassMath.formatDeclination(it))) }
            if (state.needsCalibration) append(stringResource(R.string.compass_source_calibrate))
        }
        NoteCard(label = stringResource(R.string.compass_source_label), text = source + extra)
    }
}

/**
 * 正方形仪表区：表盘在固定的指针下面转，中间是方向角和八方位名称。
 *
 * 表盘每帧直接转到最新的方向角，不再加跟随动画：读数本身已经是每帧一条（ViewModel 按帧合并），
 * 再补 90 ms 的过渡只会让表盘落后于手。没有插值也就没有「走远路」的问题：359° 到 1° 是相邻两帧各画一次，
 * 中间不经过 180°。方向角暂时没有（手机竖直）时停在最后一个角度。
 */
@Composable
private fun CompassStage(heading: Float?, dialHeading: () -> Float?) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val directions = stringArrayResource(R.array.compass_directions)

    // 最后画过的角度；只在绘制阶段读写，不是状态，不引起重组
    val lastAngle = remember { FloatArray(1) }

    val measurer = rememberTextMeasurer()
    val localDensity = LocalDensity.current
    // 表盘上的「北 东 南 西」是图形的一部分，跟着表盘转；字号按表盘缩放，不随系统字体变
    val labelBase = TextStyle(fontWeight = FontWeight.ExtraBold, color = colors.ink)
    val dirName = heading?.let { directions[HeadingMath.octant(it)] }
    val description = if (dirName != null) stringResource(R.string.compass_dial_description, dirName) else ""

    InstrumentStage(containerColor = category.container) {
        // 表盘每帧都转：指针的 Path 和四个方位字的排版只跟仪表区大小有关，放进绘制缓存，大小不变就不再新建、不再量字
        Spacer(
            Modifier
                .fillMaxSize()
                .clearAndSetSemantics { }
                .drawWithCache {
                    val s = size.minDimension / 350f
                    val c = size.center
                    // 固定指针：宽 24、高 26 的倒三角，贴着仪表区顶边
                    val pointer = Path().apply {
                        moveTo(c.x - 12f * s, 0f)
                        lineTo(c.x + 12f * s, 0f)
                        lineTo(c.x, 26f * s)
                        close()
                    }
                    // 四个方位字：北 30、其余 20
                    val labels = List(4) { k ->
                        val fontPx = (if (k == 0) 30f else 20f) * s
                        val style = labelBase.copy(fontSize = with(localDensity) { fontPx.toSp() })
                        measurer.measure(directions[k * 2], style)
                    }
                    onDrawBehind {
                        val angle = dialHeading()?.let { AngleMath.normalize(it) }?.also { lastAngle[0] = it } ?: lastAngle[0]
                        rotate(degrees = -angle, pivot = c) {
                            // 72 道刻度：每 5°，每 30° 一道长的，四个正方位最长
                            for (i in 0 until 72) {
                                val h = when {
                                    i % 18 == 0 -> 24f
                                    i % 6 == 0 -> 16f
                                    else -> 9f
                                }
                                val alpha = if (i % 6 == 0) 1f else 0.4f
                                rotate(degrees = i * 5f, pivot = c) {
                                    drawRoundRect(
                                        color = colors.ink.copy(alpha = alpha),
                                        topLeft = Offset(c.x - 1.5f * s, c.y - 158f * s),
                                        size = Size(3f * s, h * s),
                                        cornerRadius = CornerRadius(2f * s),
                                    )
                                }
                            }
                            // 字的上沿离中心 128 / 124
                            for (k in 0 until 4) {
                                val big = k == 0
                                val fontPx = (if (big) 30f else 20f) * s
                                val layout = labels[k]
                                val top = c.y - (if (big) 128f else 124f) * s
                                rotate(degrees = k * 90f, pivot = c) {
                                    drawText(
                                        layout,
                                        topLeft = Offset(c.x - layout.size.width / 2f, top + (fontPx - layout.size.height) / 2f),
                                    )
                                }
                            }
                        }
                        drawPath(pointer, colors.ink)
                    }
                },
        )
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.semantics(mergeDescendants = true) { if (description.isNotEmpty()) contentDescription = description },
        ) {
            NumericText(
                text = heading?.let(CompassMath::formatHeading) ?: stringResource(R.string.value_missing),
                style = typography.readingDial,
                color = colors.ink,
            )
            Text(
                text = dirName ?: stringResource(R.string.compass_no_heading),
                style = if (dirName != null) typography.cardTitle else typography.label,
                color = category.onContainerSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 72.dp),
            )
        }
    }
}

/**
 * 插在上一块下面的一块（提示条、临时说明）：出现时展开高度并淡入，把下面的内容平滑地顶开，消失时反过来。
 * 和上一块放在同一个 Column 里，块间距 [gap] 也一起展开（放在外层的 spacedBy 里会在第一帧就跳出一个间距）。
 */
@Composable
private fun ExpandingBelow(visible: Boolean, gap: Dp = ToolboxDimens.SectionGap, content: @Composable () -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.expandEnter(), exit = motion.collapseExit()) {
        Box(Modifier.padding(top = gap)) { content() }
    }
}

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

private fun noticeText(notice: CompassNotice): Int = when (notice) {
    CompassNotice.LOCATING -> R.string.compass_notice_locating
    CompassNotice.NO_LOCATION -> R.string.compass_notice_no_location
    CompassNotice.PERMISSION_DENIED -> R.string.compass_notice_denied
    CompassNotice.PERMISSION_PERMANENTLY_DENIED -> R.string.compass_notice_permanently_denied
    CompassNotice.LOCATION_OFF -> R.string.compass_notice_location_off
}

private fun calibrationText(accuracy: SensorAccuracy): Int = when (accuracy) {
    SensorAccuracy.HIGH -> R.string.compass_calibration_high
    SensorAccuracy.MEDIUM -> R.string.compass_calibration_medium
    SensorAccuracy.LOW -> R.string.compass_calibration_low
    SensorAccuracy.UNRELIABLE, SensorAccuracy.NO_CONTACT -> R.string.compass_calibration_unreliable
}

@Composable
private fun compassInfoRows(rangeMicroTesla: Float?): List<InfoSheetRow> {
    val range = if (rangeMicroTesla != null) {
        stringResource(R.string.compass_info_range_value, Math.round(rangeMicroTesla).toString())
    } else {
        stringResource(R.string.compass_info_range_unknown)
    }
    return listOf(
        InfoSheetRow(stringResource(R.string.compass_info_what_label), stringResource(R.string.compass_info_what)),
        InfoSheetRow(stringResource(R.string.compass_info_range_label), stringResource(R.string.compass_info_range, range)),
        InfoSheetRow(stringResource(R.string.compass_info_error_label), stringResource(R.string.compass_info_error)),
        InfoSheetRow(stringResource(R.string.compass_info_failure_label), stringResource(R.string.compass_info_failure)),
    )
}

// ── 预览 ──

@Composable
private fun CompassPreviewFrame(state: CompassUiState) {
    ToolboxTheme(reducedMotion = true) {
        CompassScreen(state, dialHeading = { state.heading }, onBack = {}, onSelectNorth = {}, onToggleHold = {}, onSkyView = {})
    }
}

private val sample = CompassUiState(heading = 247f, fieldMicroTesla = 47.3f, accuracy = SensorAccuracy.HIGH, magRangeMicroTesla = 4912f)

@Preview(name = "磁北", widthDp = 390, heightDp = 844)
@Composable
private fun CompassMagneticPreview() = CompassPreviewFrame(sample)

@Preview(name = "真北 · 已锁定", widthDp = 390, heightDp = 844)
@Composable
private fun CompassTrueNorthPreview() =
    CompassPreviewFrame(sample.copy(heading = 241.2f, trueNorthSelected = true, declination = -5.8f, held = true))

@Preview(name = "磁干扰 · 拒绝定位 · 360 dp", widthDp = 360, heightDp = 900)
@Composable
private fun CompassInterferencePreview() = CompassPreviewFrame(
    sample.copy(
        heading = 3f,
        fieldMicroTesla = 182.4f,
        interference = true,
        accuracy = SensorAccuracy.LOW,
        notice = CompassNotice.PERMISSION_DENIED,
        headingSource = HeadingSource.ACCEL_MAGNETOMETER,
    ),
)

@Preview(name = "没有磁力计", widthDp = 390, heightDp = 844)
@Composable
private fun CompassNoSensorPreview() = CompassPreviewFrame(CompassUiState(magnetometerPresent = false, headingSource = HeadingSource.NONE))
