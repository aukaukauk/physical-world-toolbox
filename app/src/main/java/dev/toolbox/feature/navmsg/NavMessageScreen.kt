package dev.toolbox.feature.navmsg

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.gnss.satelliteLabel
import dev.toolbox.feature.gps.GlobeView
import dev.toolbox.feature.gps.rememberGlobePainter
import dev.toolbox.feature.sky.drawSatelliteMarker
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.TimeZone

/** 导航电文入口。签名固定，导航图直接调用。 */
@Composable
fun NavMessageRoute(nav: AppNavigator) {
    val vm = appViewModel {
        NavMessageViewModel(
            messages = it.sources.gnssNavigationMessages?.readings,
            fixes = it.sources.location.gnssFixes,
            elapsedNanos = SystemClock::elapsedRealtimeNanos,
            wallMillis = System::currentTimeMillis,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 要放在窗边等十几分钟：接收中保持亮屏
    KeepScreenOn(state.keepScreenOn)
    NavMessageScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onTogglePause = vm::togglePause,
        onClear = vm::clear,
    )
}

/** 导航电文页面（无状态）。 */
@Composable
fun NavMessageScreen(
    state: NavMessageUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 正在看哪颗卫星的明细（NavSatRow.key）。不跨进程保存：回来时电文已经清空，存着会在那颗星再来时突然弹出
    var opened by remember { mutableStateOf<Int?>(null) }
    // 暂停 / 继续各一下：只随用户的操作变
    ToggleHaptic(on = !state.paused, origin = "navmsg")
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_nav_message),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.navmsg_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.gnssPresent) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.paused) R.string.navmsg_resume else R.string.navmsg_pause),
                            onClick = onTogglePause,
                            modifier = Modifier.fillMaxWidth(),
                            active = !state.paused,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = ready,
                        )
                    },
                    secondary = {
                        SecondaryActionButton(stringResource(R.string.navmsg_clear), onClear, enabled = state.data.total > 0)
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.navmsg_info_title),
                closeContentDescription = stringResource(R.string.navmsg_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.navmsg_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.navmsg_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.navmsg_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.navmsg_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.navmsg_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.navmsg_limit)),
                ),
            )
            SatelliteSheet(row = state.data.satellites.firstOrNull { it.key == opened }, onDismiss = { opened = null })
        },
    ) {
        if (!state.gnssPresent) {
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.navmsg_no_gnss), style = typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }

        // 只按种类换，读数变化不触发过渡；权限提示带着当时的权限状态
        val panel = when {
            !ready -> NavPanel.PROMPT
            state.showUnsupported -> NavPanel.UNSUPPORTED
            else -> NavPanel.READING
        }
        Column {
            PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
                when (shown) {
                    NavPanel.PROMPT -> PermissionPrompt(
                        state = shownPermission,
                        rationale = stringResource(R.string.navmsg_rationale),
                        onAction = onPermissionAction,
                        containerColor = category.container,
                    )
                    NavPanel.UNSUPPORTED -> InstrumentPanel(containerColor = category.container) {
                        Text(stringResource(R.string.navmsg_unsupported), style = typography.cardTitle, color = colors.ink)
                    }
                    NavPanel.READING -> OrbitStage(state)
                }
            }
            // 本机不上报电文时，下面这些永远不会有内容
            ExpandingBelow(visible = !state.showUnsupported, gap = ToolboxDimens.SectionGapCompact) {
                Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                    EphemerisTile(state.data.satellites, onOpen = { opened = it.key })
                    NavTiles(state)
                }
            }
            // 还没有电文时不显示，也不放占位的话；「清空」以后收起的过程中画的还是最后那几条
            val recent = rememberLastNonNull(state.data.recent.takeIf { it.isNotEmpty() })
            ExpandingBelow(visible = state.data.recent.isNotEmpty(), gap = ToolboxDimens.SectionGapCompact) {
                recent?.let { RecentCard(it) }
            }
        }
    }
}

/** 主读数区放什么。 */
private enum class NavPanel { PROMPT, UNSUPPORTED, READING }

/**
 * 主读数区：地球和绕着它转的卫星，下面是已收条数。卫星外圈走过的部分是星历收到了几页，齐了是整圈；
 * 每颗坐在固定的位置（[OrbitSlots]），后来的不会把前面的挤走。收到之前只有地球和两条空的轨道。
 *
 * 在收、在等还是暂停看底部按钮，读屏在条数后面念出来。这一页要亮着放十几分钟，地球单独一层，只画一次。
 */
@Composable
private fun OrbitStage(state: NavMessageUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val phase = stringResource(
        when (state.phase) {
            NavPhase.RECEIVING -> R.string.navmsg_phase_receiving
            NavPhase.WAITING -> R.string.navmsg_phase_waiting
            NavPhase.PAUSED -> R.string.navmsg_phase_paused
        },
    )
    val description = stringResource(R.string.navmsg_count_description, state.data.total, phase)
    val slots = remember { OrbitSlots() }
    val seated = remember(state.data.satellites) { slots.update(state.data.satellites) }
    val marks = seated.map { row ->
        val presence = rememberPresence(row != null)
        // 淡出的时候画最后一次的进度
        val last = rememberLastNonNull(row)
        // 换了一颗卫星就直接从它自己的进度起，不从上一颗的转过来
        val filled = key(last?.key) {
            animateFloatAsState(last?.progress?.fraction ?: 0f, motion.readingSettle(), label = "navmsg-orbit")
        }
        presence to filled
    }
    val painter = rememberGlobePainter()
    // 正对着手机时区所在的经度
    val view = remember { GlobeView(GLOBE_LATITUDE, TimeZone.getDefault().rawOffset / 240_000.0) }
    InstrumentStage(
        containerColor = category.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            val s = size.minDimension / 350f
            val o = Offset(center.x, GLOBE_CENTER_Y * s)
            val a = ORBIT_SEMI_MAJOR * s
            val b = ORBIT_SEMI_MINOR * s
            drawOrbits(colors.card.copy(alpha = 0.6f), o, a, b, front = false)
            painter.draw(this, view, o, GLOBE_RADIUS * s, colors)
            drawOrbits(colors.card, o, a, b, front = true)
        }
        Canvas(Modifier.fillMaxSize()) {
            val s = size.minDimension / 350f
            val o = Offset(center.x, GLOBE_CENTER_Y * s)
            val a = ORBIT_SEMI_MAJOR * s
            val b = ORBIT_SEMI_MINOR * s
            marks.forEachIndexed { i, (presence, filled) ->
                val alpha = presence.value
                if (alpha > 0f) {
                    val (dx, dy) = ORBIT_SPOTS[i].offset(a, b)
                    val at = Offset(o.x + dx, o.y + dy)
                    val r = 13.dp.toPx()
                    val ring = Stroke(4.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(category.container, 17.dp.toPx(), at, alpha)
                    drawCircle(colors.card, r, at, alpha)
                    drawCircle(colors.ink, r, at, 0.2f * alpha, ring)
                    if (filled.value > 0f) {
                        drawArc(colors.ink, -90f, 360f * filled.value, false, Offset(at.x - r, at.y - r), Size(r * 2, r * 2), alpha, ring)
                    }
                }
            }
        }
        HeroReading(
            value = NavFormat.count(state.data.total),
            unit = stringResource(R.string.navmsg_unit),
            style = typography.readingHex,
            unitStyle = typography.unitMedium,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 24.dp, end = 24.dp, bottom = 18.dp),
        )
    }
}

/** 两条轨道的一半：[front] 为 true 时是地球前面的那一半。 */
private fun DrawScope.drawOrbits(color: Color, center: Offset, semiMajor: Float, semiMinor: Float, front: Boolean) {
    for (tilt in ORBIT_TILTS) {
        rotate(tilt, center) {
            drawArc(
                color = color,
                startAngle = if (front) 0f else 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(center.x - semiMajor, center.y - semiMinor),
                size = Size(semiMajor * 2, semiMinor * 2),
                style = Stroke(2.dp.toPx()),
            )
        }
    }
}

// 主图的尺寸按边长 350 的设计图算
private const val GLOBE_CENTER_Y = 138f
private const val GLOBE_RADIUS = 66f
private const val ORBIT_SEMI_MAJOR = 138f
private const val ORBIT_SEMI_MINOR = 42f
private const val GLOBE_LATITUDE = 22.0

/**
 * 整行的一块，一颗卫星一根粗柱：高低是星历收到了几页，点一根看明细。底下总有五根空槽，来了卫星才长出柱子，
 * 版面不动；多于五颗时左右滑。
 */
@Composable
private fun EphemerisTile(satellites: List<NavSatRow>, onOpen: (NavSatRow) -> Unit) {
    val rows = remember(satellites) { columnOrder(satellites) }
    val rowMotion = rememberRowMotion()
    val gap = Arrangement.spacedBy(ToolboxDimens.TileGap)
    BoxWithConstraints(Modifier.whiteTile()) {
        val width = (maxWidth - TilePadding * 2 - ToolboxDimens.TileGap * (COLUMNS - 1)) / COLUMNS
        Box(Modifier.horizontalScroll(rememberScrollState(), enabled = rows.size > COLUMNS).padding(TilePadding)) {
            Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = gap) {
                repeat(COLUMNS) {
                    Box(Modifier.size(width, ColumnHeight).clip(ToolboxTheme.shapes.row).background(ToolboxTheme.colors.track))
                }
            }
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion }
                Row(horizontalArrangement = gap) {
                    // 按星座和编号排，新来的多半插在中间：淡入，后面的滑到新位置
                    rows.forEach { row ->
                        key(row.key) { MotionRow(lookahead) { SatelliteColumn(row, Modifier.width(width)) { onOpen(row) } } }
                    }
                }
                // 一颗都没有时也留出编号那一行
                if (rows.isEmpty()) ColumnLabel("", Modifier.padding(top = ColumnHeight + ToolboxDimens.TileGap))
            }
        }
    }
}

@Composable
private fun SatelliteColumn(row: NavSatRow, modifier: Modifier, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val label = satelliteLabel(row.constellation, row.svid)
    val description = stringResource(R.string.navmsg_sat_description, label, ephemerisText(row), row.count)
    val level = animateFloatAsState(row.progress?.fraction ?: 0f, ToolboxTheme.motion.readingSettle(), label = "navmsg-column")
    Column(
        modifier = modifier
            .pressable(onClick = onClick)
            .semantics { contentDescription = description }
            .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(ColumnHeight).clip(ToolboxTheme.shapes.row).background(colors.track)) {
            // 整根柱子往下沉，露出来的就是高度；底边的圆角由外面的底色裁出
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = (1f - level.value) * size.height }
                    .clip(ToolboxTheme.shapes.row)
                    .background(Category.POSITION.color.container),
            )
            // 不解的星座没有页数，写「—」
            NumericText(
                text = row.progress?.let { stringResource(R.string.navmsg_pages, it.pages, it.total) } ?: stringResource(R.string.value_missing),
                style = ToolboxTheme.typography.cardTitle,
                color = colors.ink,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
            )
            Canvas(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).size(18.dp)) {
                drawSatelliteMarker(markerOf(row.constellation), center, 17.dp.toPx(), colors.ink)
            }
        }
        ColumnLabel(label)
    }
}

/** 柱子下面的卫星编号。 */
@Composable
private fun ColumnLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = ToolboxTheme.typography.tag, color = ToolboxTheme.colors.ink, maxLines = 1, softWrap = false, modifier = modifier)
}

/** 不滑动时一排几根柱子。 */
private const val COLUMNS = 5
private val ColumnHeight = 108.dp
private val TilePadding = 14.dp

/** 闰秒、头顶方向的电离层延迟（按 GPS 广播模型，要有参数和定位）；星历齐了几颗、累计接收用时；闰秒预告和闰秒从哪来。 */
@Composable
private fun NavTiles(state: NavMessageUiState) {
    val data = state.data
    val received = data.total > 0
    val leap = data.leap
    val seconds = stringResource(R.string.navmsg_unit_seconds)
    ReadingCardRow {
        ReadingTile(stringResource(R.string.navmsg_leap_current), leap?.current?.toString(), seconds)
        ReadingTile(
            label = stringResource(R.string.navmsg_zenith),
            value = state.zenithDelayMeters?.let(NavFormat::meters),
            unit = stringResource(R.string.navmsg_unit_meters),
        )
    }
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.navmsg_ephemeris_sats),
            value = if (received) data.ephemerisSatellites.toString() else null,
            unit = stringResource(R.string.navmsg_ephemeris_of, data.decodableSatellites),
        )
        ReadingTile(
            label = stringResource(R.string.navmsg_elapsed),
            value = if (received) NavFormat.elapsed(state.receivedSeconds) else null,
            unit = null,
        )
    }
    val upcomingDay = leap?.upcomingEpochDay
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.navmsg_leap_upcoming),
            value = leap?.upcomingValue?.toString(),
            unit = seconds,
            sentence = if (leap != null && upcomingDay == null) stringResource(R.string.navmsg_leap_none) else null,
        )
        // 有预告时改写从哪一天起生效：预告的是在那一天末尾生效，也就是次日 0 时（UTC）
        if (upcomingDay != null) {
            ReadingTile(stringResource(R.string.navmsg_leap_after), NavFormat.date(upcomingDay + 1), unit = null)
        } else {
            ReadingTile(
                label = stringResource(R.string.navmsg_leap_source),
                value = null,
                unit = null,
                sentence = when (leap?.source) {
                    LeapSource.GPS -> stringResource(R.string.navmsg_source_gps)
                    LeapSource.GALILEO -> stringResource(R.string.navmsg_source_galileo)
                    null -> null
                },
            )
        }
    }
}

/** 一颗卫星的明细：收到几条、星历收到几页，齐了再加轨道的几个数。打开着的时候照常更新。 */
@Composable
private fun SatelliteSheet(row: NavSatRow?, onDismiss: () -> Unit) {
    val shown = rememberLastNonNull(row)
    ToolSheet(
        visible = row != null,
        onDismiss = onDismiss,
        accentColor = Category.POSITION.color.container,
        title = shown?.let { satelliteLabel(it.constellation, it.svid) }.orEmpty(),
        closeContentDescription = stringResource(R.string.navmsg_close_sat),
    ) {
        if (shown == null) return@ToolSheet
        val detail = shown.detail
        SheetLine(stringResource(R.string.navmsg_sat_count), shown.count.toString(), stringResource(R.string.navmsg_unit))
        SheetLine(stringResource(R.string.navmsg_sat_ephemeris), ephemerisText(shown), sentence = true)
        if (detail is NavSatDetail.Ephemeris) {
            SheetLine(
                stringResource(R.string.navmsg_sat_axis),
                NavFormat.kilometers(detail.semiMajorAxisMeters),
                stringResource(R.string.navmsg_unit_kilometers),
            )
            SheetLine(stringResource(R.string.navmsg_sat_eccentricity), NavFormat.eccentricity(detail.eccentricity))
            SheetLine(stringResource(R.string.navmsg_sat_inclination), stringResource(R.string.navmsg_degrees, NavFormat.degrees(detail.inclinationDeg)))
            detail.healthy?.let {
                SheetLine(
                    stringResource(R.string.navmsg_sat_health),
                    stringResource(if (it) R.string.navmsg_sat_healthy else R.string.navmsg_sat_unhealthy),
                    sentence = true,
                )
            }
        }
        val trusted = (detail as? NavSatDetail.Ephemeris)?.trusted ?: (detail as? NavSatDetail.Partial)?.trusted ?: false
        if (trusted) {
            SheetLine(stringResource(R.string.navmsg_sat_check), stringResource(R.string.navmsg_verdict_trusted), sentence = true)
        }
    }
}

/** 卡里的一行：名称在左，读数在右。[sentence] 为 true 时读数是一句话。 */
@Composable
private fun SheetLine(label: String, value: String, unit: String? = null, sentence: Boolean = false) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = typography.bodyStrong, color = colors.onInkSecondary, modifier = Modifier.weight(1f).alignByBaseline())
        if (sentence) {
            Text(value, style = typography.cardTitle, color = colors.onInk, modifier = Modifier.alignByBaseline())
        } else {
            HeroReading(
                value = value,
                unit = unit,
                style = typography.readingStat,
                unitStyle = typography.bodyStrong,
                color = colors.onInk,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

/** 星历收到几页：「2 / 3 页」；不解的星座写「未解码」。 */
@Composable
private fun ephemerisText(row: NavSatRow): String =
    row.progress?.let { stringResource(R.string.navmsg_sat_pages, it.pages, it.total) } ?: stringResource(R.string.navmsg_verdict_not_decoded)

/** 最近 5 条：一行说明、一段十六进制，不带标题。 */
@Composable
private fun RecentCard(recent: List<NavRecent>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(description = stringResource(R.string.navmsg_raw_description)) {
        recent.forEach { entry ->
            key(entry.seq) {
                Column(
                    modifier = Modifier.semantics(mergeDescendants = true) { },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(recentTitle(entry), style = typography.label, color = colors.ink)
                    // 长串用会换行的 Text，不用 NumericText（单行会裁）
                    Text(entry.hex, style = typography.numericCaption, color = colors.inkSecondary)
                }
            }
        }
    }
}

@Composable
private fun recentTitle(entry: NavRecent): String {
    val sub = entry.subframe
    val position = when {
        sub == null -> null
        entry.type == NavTypes.GALILEO_INAV -> stringResource(R.string.navmsg_word_type, sub)
        entry.page != null -> stringResource(R.string.navmsg_subframe_page, sub, entry.page)
        else -> stringResource(R.string.navmsg_subframe, sub)
    }
    return listOfNotNull(
        satelliteLabel(entry.constellation, entry.svid),
        typeName(entry.type),
        position,
        stringResource(verdictText(entry.verdict)),
    ).joinToString(SEPARATOR)
}

@Composable
private fun typeName(type: Int): String = when (type) {
    NavTypes.GPS_L1CA -> stringResource(R.string.navmsg_type_gps_l1ca)
    NavTypes.GPS_L2CNAV -> stringResource(R.string.navmsg_type_gps_l2cnav)
    NavTypes.GPS_L5CNAV -> stringResource(R.string.navmsg_type_gps_l5cnav)
    NavTypes.GPS_CNAV2 -> stringResource(R.string.navmsg_type_gps_cnav2)
    NavTypes.SBAS_L1 -> stringResource(R.string.navmsg_type_sbas)
    NavTypes.GLONASS_L1CA -> stringResource(R.string.navmsg_type_glonass)
    NavTypes.QZSS_L1CA -> stringResource(R.string.navmsg_type_qzss)
    NavTypes.BEIDOU_D1 -> stringResource(R.string.navmsg_type_beidou_d1)
    NavTypes.BEIDOU_D2 -> stringResource(R.string.navmsg_type_beidou_d2)
    NavTypes.BEIDOU_CNAV1 -> stringResource(R.string.navmsg_type_beidou_cnav1)
    NavTypes.BEIDOU_CNAV2 -> stringResource(R.string.navmsg_type_beidou_cnav2)
    NavTypes.GALILEO_INAV -> stringResource(R.string.navmsg_type_galileo_inav)
    NavTypes.GALILEO_FNAV -> stringResource(R.string.navmsg_type_galileo_fnav)
    NavTypes.IRNSS_L5CA -> stringResource(R.string.navmsg_type_navic)
    else -> stringResource(R.string.navmsg_type_unknown, type)
}

@StringRes
private fun verdictText(verdict: NavVerdict): Int = when (verdict) {
    NavVerdict.PARITY_OK -> R.string.navmsg_verdict_parity_ok
    NavVerdict.PARITY_FAILED -> R.string.navmsg_verdict_parity_failed
    NavVerdict.TRUSTED -> R.string.navmsg_verdict_trusted
    NavVerdict.CRC_OK -> R.string.navmsg_verdict_crc_ok
    NavVerdict.CRC_FAILED -> R.string.navmsg_verdict_crc_failed
    NavVerdict.BAD_FORMAT -> R.string.navmsg_verdict_bad_format
    NavVerdict.NOT_DECODED -> R.string.navmsg_verdict_not_decoded
}

/** 拼接用的分隔符（同蓝牙扫描页，直接写在代码里）。 */
private const val SEPARATOR = " · "

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

private val previewData = NavUiData(
    total = 214,
    counts = NavCounts(gps = 96, beidou = 71, galileo = 39, glonass = 8),
    leap = NavLeap(current = 18, source = LeapSource.GPS),
    ephemerisSatellites = 2,
    gpsIono = GpsIono(
        alpha = listOf(1.1176e-8, 7.4506e-9, -5.9605e-8, -5.9605e-8),
        beta = listOf(90_112.0, 0.0, -196_610.0, -65_536.0),
    ),
    galileoIono = GalileoIono(ai0 = 46.25, ai1 = 0.2421875, ai2 = 0.0089),
    satellites = listOf(
        NavSatRow(NavTypes.GPS, 5, 31, NavSatDetail.Ephemeris(26_559_592.0, 0.0123, 55.1, healthy = true, trusted = false)),
        NavSatRow(NavTypes.GPS, 13, 22, NavSatDetail.Partial(2, 3, trusted = false)),
        NavSatRow(NavTypes.BEIDOU, 23, 71, NavSatDetail.NotDecoded),
        NavSatRow(NavTypes.GALILEO, 11, 39, NavSatDetail.Ephemeris(29_600_318.0, 0.0002, 56.0, healthy = true, trusted = false)),
        NavSatRow(NavTypes.GLONASS, 7, 8, NavSatDetail.NotDecoded),
    ),
    decodableSatellites = 3,
    recent = listOf(
        NavRecent(213, NavTypes.GPS_L1CA, 5, 4, 18, NavVerdict.PARITY_OK, "22C0001B 1F4A2C83 0E38F0A1 3C2F0011 2AC401B4 0E4F7A21 0F00C3D4 01C0FF32 2F1E0C44 3FFFFFC0"),
        NavRecent(212, NavTypes.GALILEO_INAV, 11, 5, null, NavVerdict.CRC_OK, "15B90A48 0001D21C 7E000000 40000000 00000000 00000000 00A1B2C3 40"),
        NavRecent(211, NavTypes.BEIDOU_D1, 23, 3, null, NavVerdict.NOT_DECODED, "38902714 0A2B3C4D 1E2F3A4B 05060708 090A0B0C 0D0E0F10 11121314 15161718 191A1B1C 1D1E1F20"),
    ),
    gpsWeek = 2_396,
    gpsTow = 252_816,
)

@Composable
private fun NavMessagePreview(state: NavMessageUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        NavMessageScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "导航电文 · 接收中", widthDp = 390, heightDp = 1300)
@Composable
private fun NavMessageReceivingPreview() = NavMessagePreview(
    NavMessageUiState(receiving = true, receivedSeconds = 754, data = previewData, hasFix = true, zenithDelayMeters = 4.68),
)

@Preview(name = "导航电文 · 八颗、有闰秒预告", widthDp = 390, heightDp = 1300)
@Composable
private fun NavMessageManyPreview() = NavMessagePreview(
    NavMessageUiState(
        receiving = true,
        receivedSeconds = 1_020,
        data = previewData.copy(
            total = 1_286,
            leap = NavLeap(current = 18, source = LeapSource.GPS, upcomingEpochDay = 20_818, upcomingValue = 19),
            satellites = previewData.satellites + listOf(
                NavSatRow(NavTypes.GPS, 18, 40, NavSatDetail.Partial(1, 3, trusted = false)),
                NavSatRow(NavTypes.GPS, 24, 12, NavSatDetail.Partial(0, 3, trusted = false)),
                NavSatRow(NavTypes.GALILEO, 30, 26, NavSatDetail.Partial(3, 4, trusted = false)),
            ),
            decodableSatellites = 6,
        ),
        hasFix = true,
        zenithDelayMeters = 4.68,
    ),
)

@Preview(name = "导航电文 · 一颗卫星的明细", widthDp = 390, heightDp = 600)
@Composable
private fun NavMessageSatellitePreview() = ToolboxTheme(reducedMotion = true) {
    SatelliteSheet(previewData.satellites.first(), onDismiss = {})
}

@Preview(name = "导航电文 · 等待", widthDp = 390, heightDp = 844)
@Composable
private fun NavMessageWaitingPreview() = NavMessagePreview(NavMessageUiState(receiving = true, waitedSeconds = 12))

@Preview(name = "导航电文 · 一直没有电文", widthDp = 390, heightDp = 844)
@Composable
private fun NavMessageSilentPreview() = NavMessagePreview(NavMessageUiState(receiving = true, waitedSeconds = 75))

@Preview(name = "导航电文 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun NavMessageUnsupportedPreview() = NavMessagePreview(NavMessageUiState(receiving = true, unsupported = true))

@Preview(name = "导航电文 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun NavMessagePermissionPreview() = NavMessagePreview(
    NavMessageUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "导航电文 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun NavMessageNoGnssPreview() = NavMessagePreview(NavMessageUiState(gnssPresent = false))

@Preview(name = "导航电文 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun NavMessageLargeFontPreview() = NavMessagePreview(
    NavMessageUiState(receiving = true, paused = true, receivedSeconds = 3_720, data = previewData),
)
