package dev.toolbox.feature.sensorlist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.feature.datasource.DetailFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TitleFit
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.sharedCard

/**
 * 全传感器列表页面（无状态）。
 *
 * 版式按稿子：分类色主读数区（「这台手机」、传感器个数、厂商私有和只在变化时上报的个数），
 * 下面「全部传感器」一行一个、点开是该传感器的数据源页（原始读数）。稿子之外加了搜索框、分组与排序，
 * 和「展开参数」（每行列出版本、量程、分辨率、功耗、采样间隔、FIFO、唤醒、上报方式）。
 * 列表是静态信息，不订阅传感器，所以没有稿子里的「暂停刷新」。「导出列表」把整份清单写成 CSV（[SensorListCsv]）
 * 交给系统分享面板；写失败、没有能接收的应用时按钮上方一条红色提示。
 */
@Composable
fun SensorListScreen(
    counts: SensorCounts,
    items: List<SensorListItem>,
    options: SensorListOptions,
    export: SensorExportState,
    onBack: () -> Unit,
    onQuery: (String) -> Unit,
    onGrouping: (SensorGrouping) -> Unit,
    onSort: (SensorSort) -> Unit,
    onToggleDetails: () -> Unit,
    onSensor: (SourceKey) -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.DEVICE.color
    // 已知类型的中文名，筛选、排序、行上的副标题都用
    val titleIds = remember(items) { items.mapNotNull { it.entry.typeInfo?.title }.distinct() }
    val titleTexts = titleIds.map { stringResource(it) }
    val titles = remember(titleIds, titleTexts) { titleIds.zip(titleTexts).toMap() }
    val titleOf: (SensorEntry) -> String? = remember(titles) { { e: SensorEntry -> e.typeInfo?.title?.let(titles::get) } }
    val groups = remember(items, options.query, options.sort, options.grouping, titleOf) {
        SensorListLogic.arrange(items, options.query, options.sort, options.grouping, titleOf)
    }
    ToolScaffold(
        title = stringResource(R.string.tool_sensor_list),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sensorlist_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            Column {
                // 导出失败的提示在按钮上方展开、收起；和按钮之间的 10 放在展开的那一块里，收起到最后不跳
                AnimatedVisibility(
                    visible = export == SensorExportState.Failed,
                    enter = ToolboxTheme.motion.expandEnter(),
                    exit = ToolboxTheme.motion.collapseExit(),
                ) {
                    Box(Modifier.padding(bottom = 10.dp)) { ExportFailedStrip() }
                }
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                if (export == SensorExportState.Working) R.string.sensorlist_exporting else R.string.sensorlist_export,
                            ),
                            onClick = onExport,
                            modifier = Modifier.fillMaxWidth(),
                            // 清单是空的（模拟器、电视盒子）时没有可导出的
                            enabled = items.isNotEmpty() && export != SensorExportState.Working,
                        )
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.sensorlist_info_title),
                closeContentDescription = stringResource(R.string.sensorlist_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.sensorlist_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.sensorlist_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.sensorlist_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.sensorlist_info_failure)),
                ),
            )
        },
    ) {
        CountPanel(counts)
        if (items.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.sensorlist_empty_title),
                message = stringResource(R.string.sensorlist_empty_message),
                icon = SourceIcons.Sensor,
            )
            return@ToolScaffold
        }
        SearchField(options.query, onQuery)
        ArrangeCard(options, onGrouping, onSort)
        ListHeader(
            matches = groups.sumOf { it.items.size },
            filtered = options.query.isNotBlank(),
            details = options.details,
            onToggleDetails = onToggleDetails,
        )
        if (groups.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.sensorlist_no_match_title),
                message = stringResource(R.string.sensorlist_no_match_message),
                icon = SourceIcons.Sensor,
            )
        }
        val rows = remember(groups) { SensorListLogic.rows(groups) }
        if (rows.isNotEmpty()) {
            // 分组标题和传感器行摊平在同一列里、各有自己的键：换排序、换分组、筛选时同一个传感器还是同一行，
            // 滑到新位置（跨组也一样），新出现的淡入。每行只有一份，打开数据源页的卡片（sharedCard）不会同键两张
            val rowMotion = rememberRowMotion()
            // 「展开参数」同时改变每一行的高度：这时行的位置不补位（补位会按展开后的位置先跳过去、中间空出缝），
            // 跟着展开一起自然往下推；展开完再恢复补位
            val detailsMotion = updateTransition(options.details, label = "details")
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion && !detailsMotion.isRunning }
                Column(verticalArrangement = Arrangement.spacedBy(RowGap)) {
                    rows.forEach { row ->
                        key(row.key) {
                            MotionRow(lookahead) {
                                when (row) {
                                    is SensorListRow.Header -> GroupHeader(row)
                                    is SensorListRow.Sensor -> {
                                        val item = row.item
                                        SensorRow(item, titleOf(item.entry), detailsMotion, onClick = { onSensor(item.entry.key) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        NoteBar(stringResource(R.string.sensorlist_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 行间距 8，和首页列表、厂商私有传感器页一样。 */
private val RowGap = 8.dp

/**
 * 分组标题。上面留 4；不是第一组时再多留「块间距 − 行间距」，和以前每组单独一块时的间距一样
 * （上一组最后一行到这个标题 12 + 4）。
 */
@Composable
private fun GroupHeader(header: SensorListRow.Header) {
    val top = if (header.first) 4.dp else 4.dp + ToolboxDimens.SectionGapCompact - RowGap
    Text(
        text = stringResource(R.string.sensorlist_group_header, groupTitle(header.group), header.count),
        style = ToolboxTheme.typography.sectionLabel,
        color = ToolboxTheme.colors.inkSecondary,
        modifier = Modifier
            .padding(top = top)
            .semantics { heading() },
    )
}

/** 导出失败的提示：红底胶囊，和记录详情页操作失败的提示一个样子。 */
@Composable
private fun ExportFailedStrip() {
    val colors = ToolboxTheme.colors
    Text(
        text = stringResource(R.string.sensorlist_export_failed),
        style = ToolboxTheme.typography.sectionLabel,
        color = colors.onAlert,
        modifier = Modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.alert)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

// ── 主读数区 ──

@Composable
private fun CountPanel(counts: SensorCounts) {
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(R.string.sensorlist_this_phone))
        val description = stringResource(R.string.sensorlist_count_description, counts.total)
        HeroReading(
            value = counts.total.toString(),
            unit = stringResource(R.string.unit_sensors),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            stringResource(R.string.sensorlist_summary, counts.vendorPrivate, counts.onChange),
            style = typography.bodyStrong,
            color = colors.ink,
        )
        if (counts.merged > 0) {
            Text(
                stringResource(R.string.sensorlist_merged, counts.raw),
                style = typography.label,
                color = category.onContainerSecondary,
            )
        }
    }
}

// ── 搜索、分组、排序 ──

/** 搜索框：白底胶囊，单行，键盘上的「搜索」收起键盘。有字时右边一个「清除」。 */
@Composable
private fun SearchField(text: String, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(text)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    val description = stringResource(R.string.sensorlist_search_description)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.card)
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .padding(vertical = 12.dp),
        ) {
            if (field.text.isEmpty()) {
                Text(stringResource(R.string.sensorlist_search_hint), style = typography.segment, color = colors.inkSecondary)
            }
            BasicTextField(
                state = field,
                textStyle = typography.segment.copy(color = colors.ink),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                onKeyboardAction = { focus.clearFocus() },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = description },
            )
        }
        // 「清除」有字时从右边展开出来、清空后收回，输入框的宽度跟着平滑地变
        val motion = ToolboxTheme.motion
        AnimatedVisibility(visible = field.text.isNotEmpty(), enter = sideEnter(motion), exit = sideExit(motion)) {
            SmallPillButton(
                text = stringResource(R.string.sensorlist_search_clear),
                onClick = {
                    field.clearText()
                    focus.clearFocus()
                },
                containerColor = colors.track,
            )
        }
    }
}

/**
 * 一行里横着插进来的小按钮出现：宽度从右边展开（[ToolboxMotion.layoutChange]）并淡入（[ToolboxMotion.itemFade]）。
 * [ToolboxMotion.expandEnter] 的横向版本；「减少动态效果」时没有动画。
 */
private fun sideEnter(motion: ToolboxMotion): EnterTransition =
    if (motion.reduced) {
        EnterTransition.None
    } else {
        expandHorizontally(motion.layoutChange(IntSize.VisibilityThreshold), expandFrom = Alignment.Start) + fadeIn(motion.itemFade())
    }

/** [sideEnter] 的反过程：淡出并收起宽度。 */
private fun sideExit(motion: ToolboxMotion): ExitTransition =
    if (motion.reduced) {
        ExitTransition.None
    } else {
        shrinkHorizontally(motion.layoutChange(IntSize.VisibilityThreshold), shrinkTowards = Alignment.Start) + fadeOut(motion.itemFade())
    }

@Composable
private fun ArrangeCard(options: SensorListOptions, onGrouping: (SensorGrouping) -> Unit, onSort: (SensorSort) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val groupings = listOf(SensorGrouping.NONE, SensorGrouping.KIND, SensorGrouping.VENDOR, SensorGrouping.REPORTING)
    val sorts = listOf(SensorSort.DEFAULT, SensorSort.NAME, SensorSort.RATE, SensorSort.POWER)
    // 每格按文字宽度、不折行（等宽的 OptionGroup 在大字下把「上报方式」折成「上报方 / 式」），放不下时横向滚动
    ControlCard(title = stringResource(R.string.sensorlist_arrange_title)) {
        Text(stringResource(R.string.sensorlist_group_label), style = typography.label, color = colors.inkSecondary)
        ScrollingOptionGroup(
            labels = listOf(
                stringResource(R.string.sensorlist_group_none),
                stringResource(R.string.sensorlist_group_kind),
                stringResource(R.string.sensorlist_group_vendor),
                stringResource(R.string.sensorlist_group_reporting),
            ),
            selectedIndex = groupings.indexOf(options.grouping),
            onSelect = { onGrouping(groupings[it]) },
        )
        Text(stringResource(R.string.sensorlist_sort_label), style = typography.label, color = colors.inkSecondary)
        ScrollingOptionGroup(
            labels = listOf(
                stringResource(R.string.sensorlist_sort_default),
                stringResource(R.string.sensorlist_sort_name),
                stringResource(R.string.sensorlist_sort_rate),
                stringResource(R.string.sensorlist_sort_power),
            ),
            selectedIndex = sorts.indexOf(options.sort),
            onSelect = { onSort(sorts[it]) },
        )
    }
}

/** 「全部传感器」标题行：标题、「点开看原始读数」（搜索时是「找到 N 个」），右边「展开参数」。 */
@Composable
private fun ListHeader(matches: Int, filtered: Boolean, details: Boolean, onToggleDetails: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.sensorlist_list_title),
                style = typography.secondaryButton,
                color = colors.ink,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                if (filtered) stringResource(R.string.sensorlist_matches, matches) else stringResource(R.string.sensorlist_list_hint),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
        SmallPillButton(
            text = stringResource(if (details) R.string.sensorlist_details_hide else R.string.sensorlist_details_show),
            onClick = onToggleDetails,
        )
    }
}

@Composable
private fun groupTitle(key: SensorGroupKey): String = when (key) {
    SensorGroupKey.All -> stringResource(R.string.sensorlist_group_all)
    is SensorGroupKey.Kind -> stringResource(key.kind.label)
    is SensorGroupKey.Reporting -> stringResource(key.mode.label)
    is SensorGroupKey.Vendor -> key.vendor.ifEmpty { stringResource(R.string.sensorlist_vendor_blank) }
}

// ── 一行 ──

/**
 * 一行：和首页「全部传感器」、厂商私有传感器页的行同一个样式（白底圆角、分类色圆点图标、名称、副标题、小标签）。
 * 厂商传感器的名字常是一长串不带空格的 `xxx.sensor.yyy`，在「.」「_」后面断行（[TitleFit.breakable]）。
 * 展开参数时，下面再列硬件参数。
 */
@Composable
private fun SensorRow(item: SensorListItem, title: String?, details: Transition<Boolean>, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val e = item.entry
    val type = title ?: e.stringType.ifEmpty { e.type.toString() }
    val subtitle = if (e.vendor.isBlank()) type else stringResource(R.string.sensorlist_subtitle, type, e.vendor)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sharedCard(Routes.dataSource(e.key), ToolboxTheme.shapes.row)
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .background(colors.card)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // 28 dp 分类色圆里一个 18 dp 图标，装饰，读屏跳过
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(e.category.color.container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SourceIcons.Sensor, contentDescription = null, tint = colors.ink, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(TitleFit.breakable(SensorListLogic.displayName(e) { title }), style = typography.segment, color = colors.ink)
            Text(TitleFit.breakable(subtitle), style = typography.label, color = colors.inkSecondary)
            FlowRow(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Tag(stringResource(e.kind.label), compact = true)
                Tag(rateText(e.info), compact = true)
                when {
                    e.hasWakeUpVariant -> Tag(stringResource(R.string.sensorlist_tag_has_wakeup), compact = true)
                    e.isWakeUp -> Tag(stringResource(R.string.sensorlist_tag_wakeup), compact = true)
                }
                if (item.extras?.dynamic == true) Tag(stringResource(R.string.sensorlist_tag_dynamic), compact = true)
            }
            // 展开参数：每行的参数从摘要下面展开出来（展开时外面不补位，见列表那里）
            details.AnimatedVisibility(visible = { it }, enter = ToolboxTheme.motion.expandEnter(), exit = ToolboxTheme.motion.collapseExit()) {
                SensorDetails(item, title)
            }
        }
    }
}

/** 采样率标签：连续上报的写「最高 N Hz」，其余写上报方式。 */
@Composable
private fun rateText(info: SensorHardwareInfo): String {
    val hz = info.nominalRateHz?.let { DetailFormat.rate(it) }
    return if (hz != null) stringResource(R.string.sensorlist_rate_max, hz) else stringResource(info.reportingMode.label)
}

/** 展开的硬件参数：左边项目名，右边值；量程、分辨率带上已知类型的单位。 */
@Composable
private fun SensorDetails(item: SensorListItem, title: String?) {
    val e = item.entry
    val info = e.info
    val extras = item.extras
    val missing = stringResource(R.string.value_missing)
    val unit = e.typeInfo?.unit?.let { stringResource(it) }
    // 角度的「°」紧跟数字（「360°」）；其余单位和数字之间用不换行空格，不拆到两行
    fun withUnit(v: String): String = when (unit) {
        null -> v
        DEGREE -> "$v$unit"
        else -> "$v\u00A0$unit"
    }
    val rows = buildList {
        add(
            stringResource(R.string.sensorlist_detail_type) to
                stringResource(R.string.sensorlist_detail_type_value, title ?: e.stringType.ifEmpty { missing }, e.type),
        )
        if (title != null && e.stringType.isNotEmpty()) add("" to e.stringType)
        add(stringResource(R.string.sensorlist_detail_version) to info.version.toString())
        add(stringResource(R.string.sensorlist_detail_range) to withUnit(DetailFormat.hardware(info.maximumRange)))
        add(stringResource(R.string.sensorlist_detail_resolution) to withUnit(DetailFormat.hardware(info.resolution)))
        add(stringResource(R.string.sensorlist_detail_power) to stringResource(R.string.sensorlist_detail_power_value, DetailFormat.hardware(info.powerMilliAmps)))
        val maxDelay = extras?.maxDelayMicros?.takeIf { it > 0 }
        add(
            stringResource(R.string.sensorlist_detail_delay) to when {
                info.minDelayMicros <= 0 -> stringResource(R.string.sensorlist_detail_delay_none)
                maxDelay != null -> stringResource(R.string.sensorlist_detail_delay_range, info.minDelayMicros.toString(), maxDelay.toString())
                else -> stringResource(R.string.sensorlist_detail_delay_min, info.minDelayMicros.toString())
            },
        )
        add(
            stringResource(R.string.sensorlist_detail_fifo) to when {
                extras == null -> missing
                extras.fifoMax <= 0 && extras.fifoReserved <= 0 -> stringResource(R.string.sensorlist_detail_fifo_none)
                else -> stringResource(R.string.sensorlist_detail_fifo_value, extras.fifoReserved, extras.fifoMax)
            },
        )
        add(
            stringResource(R.string.sensorlist_detail_wakeup) to stringResource(
                when {
                    e.hasWakeUpVariant -> R.string.sensorlist_detail_wakeup_both
                    e.isWakeUp -> R.string.sensorlist_detail_wakeup_yes
                    else -> R.string.sensorlist_detail_wakeup_no
                },
            ),
        )
        add(stringResource(R.string.sensorlist_detail_reporting) to stringResource(e.reportingMode.label))
    }
    // 参数名一栏按最长的名称量宽度：系统字体放大后「采样间隔」「上报方式」也不折成「采样间 / 隔」
    val labelStyle = ToolboxTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labels = rows.map { it.first }
    val labelWidth = remember(labels, labelStyle, density) {
        val widest = labels.maxOfOrNull { measurer.measure(it, labelStyle, softWrap = false, maxLines = 1).size.width } ?: 0
        with(density) { widest.toDp() }.coerceAtLeast(DetailLabelMinWidth)
    }
    Column(
        modifier = Modifier.padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { (label, value) -> DetailLine(label, value, labelWidth) }
    }
}

@Composable
private fun DetailLine(label: String, value: String, labelWidth: Dp) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = typography.labelSmall, color = colors.inkSecondary, maxLines = 1, softWrap = false, modifier = Modifier.width(labelWidth).alignByBaseline())
        // 两种字号按首行基线对齐，值折成多行时也只对齐第一行
        Text(TitleFit.breakable(value), style = typography.label, color = colors.ink, modifier = Modifier.weight(1f).alignByBaseline())
    }
}

private const val DEGREE = "°"

/** 参数名一栏至少这么宽（默认字号下正好放得下四个字），各行的值左边对齐。 */
private val DetailLabelMinWidth = 56.dp

// ── 预览 ──

private fun previewEntry(
    type: Int,
    name: String,
    vendor: String,
    key: SourceKey,
    mode: ReportingMode = ReportingMode.CONTINUOUS,
    minDelay: Int = 5_000,
    wake: Boolean = false,
    variant: Boolean = false,
): SensorEntry {
    val info = SensorHardwareInfo(
        name = name,
        vendor = vendor,
        version = 1,
        maximumRange = 78.4532f,
        resolution = 0.0023956299f,
        powerMilliAmps = 0.17f,
        minDelayMicros = minDelay,
        reportingMode = mode,
        isWakeUp = wake,
        requestedPeriodMicros = 16_667,
        type = type,
        stringType = "",
    )
    val typeInfo = SensorTypes[type]
    return SensorEntry(
        key = key,
        type = type,
        stringType = if (type >= 65_536) "qti.sensor.amd" else "android.sensor.accelerometer",
        name = name,
        vendor = vendor,
        typeInfo = typeInfo,
        isVendorPrivate = type >= 65_536,
        reportingMode = mode,
        isWakeUp = wake,
        hasWakeUpVariant = variant,
        isDefault = true,
        info = info,
    )
}

private val previewItems = listOf(
    previewEntry(1, "LSM6DSO Accelerometer Non-wakeup", "STMicroelectronics", SourceKey.Builtin(DataSourceId.ACCELEROMETER), variant = true),
    previewEntry(5, "TCS3701 Ambient Light Sensor", "AMS", SourceKey.Builtin(DataSourceId.LIGHT), mode = ReportingMode.ON_CHANGE, minDelay = 0),
    previewEntry(65_571, "qti.sensor.amd_lite Wakeup", "Qualcomm", SourceKey.Sensor(65_571, "amd", "Qualcomm", true), mode = ReportingMode.ON_CHANGE, minDelay = 0, wake = true),
).mapIndexed { i, e -> SensorListItem(e, SensorExtras(200_000, 300, 10_000, dynamic = false, additionalInfo = false), i) }

@Composable
private fun SensorListPreviewFrame(
    options: SensorListOptions,
    items: List<SensorListItem> = previewItems,
    export: SensorExportState = SensorExportState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        SensorListScreen(
            counts = SensorListLogic.counts(items.map { it.entry }, items.size + 1),
            items = items,
            options = options,
            export = export,
            onBack = {},
            onQuery = {},
            onGrouping = {},
            onSort = {},
            onToggleDetails = {},
            onSensor = {},
            onExport = {},
        )
    }
}

@Preview(name = "全传感器列表", widthDp = 390, heightDp = 1400)
@Composable
private fun SensorListPreview() = SensorListPreviewFrame(SensorListOptions())

@Preview(name = "全传感器列表 · 按来历分组、展开参数（窄屏大字）", widthDp = 360, heightDp = 2400, fontScale = 1.5f)
@Composable
private fun SensorListDetailsPreview() =
    SensorListPreviewFrame(SensorListOptions(grouping = SensorGrouping.KIND, details = true), export = SensorExportState.Failed)

@Preview(name = "全传感器列表 · 没有", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListEmptyPreview() = SensorListPreviewFrame(SensorListOptions(), items = emptyList())
