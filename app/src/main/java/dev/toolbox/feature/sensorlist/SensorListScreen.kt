package dev.toolbox.feature.sensorlist

import android.hardware.Sensor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorKind
import dev.toolbox.feature.datasource.DetailFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.ListRow
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SearchField
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.TitleFit
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 传感器列表页面（无状态）。
 *
 * 主读数区是传感器个数和按来历分的一条构成条，下面搜索框和一整张清单，一行一个。点一行从底部弹出它的全部参数，
 * 再从那里进读数页。列表是静态信息，不订阅传感器。「导出清单」把整份清单写成 CSV（[SensorListCsv]）
 * 交给系统分享面板；写失败、没有能接收的应用时按钮上方一条红色提示。
 */
@Composable
fun SensorListScreen(
    counts: SensorCounts,
    items: List<SensorListItem>,
    query: String,
    export: SensorExportState,
    onBack: () -> Unit,
    onQuery: (String) -> Unit,
    onSensor: (SourceKey) -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
    initialOpen: Int? = null,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 点开的是哪一行（[SensorListItem.index]），没点开时为 null
    var open by rememberSaveable { mutableStateOf(initialOpen) }
    val category = Category.DEVICE.color
    // 认得的类型的中文名，筛选和行上都用
    val titleIds = remember(items) { items.mapNotNull { it.entry.typeInfo?.title }.distinct() }
    val titleTexts = titleIds.map { stringResource(it) }
    val titles = remember(titleIds, titleTexts) { titleIds.zip(titleTexts).toMap() }
    val titleOf: (SensorEntry) -> String? = remember(titles) { { e: SensorEntry -> e.typeInfo?.title?.let(titles::get) } }
    val shown = remember(items, query, titleOf) { SensorListLogic.filter(items, query, titleOf) }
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
            SpecSheet(
                item = open?.let(items::getOrNull),
                titleOf = titleOf,
                onDismiss = { open = null },
                onReadings = {
                    open = null
                    onSensor(it)
                },
            )
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_sensor_list),
                what = stringResource(R.string.sensorlist_info_what),
                principle = stringResource(R.string.sensorlist_info_principle),
                usage = stringResource(R.string.sensorlist_info_usage),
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
        SearchField(query, onQuery, stringResource(R.string.sensorlist_search_hint))
        if (shown.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.sensorlist_no_match_title),
                message = stringResource(R.string.sensorlist_no_match_message),
                icon = SourceIcons.Sensor,
            )
        } else {
            // 搜索时留下的行滑到新位置，新出现的淡入，卡片跟着变高变矮
            val rowMotion = rememberRowMotion()
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)
                        .animateContentSize(ToolboxTheme.motion.layoutChange())
                        .padding(vertical = 8.dp),
                ) {
                    shown.forEach { item ->
                        key(item.index) {
                            MotionRow(lookahead) { SensorRow(item.entry, titleOf(item.entry), onClick = { open = item.index }) }
                        }
                    }
                }
            }
        }
    }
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
            .background(colors.alert, ToolboxTheme.shapes.pill)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

// ── 主读数区 ──

/** 个数，和按来历分成几段的一条：越深的越靠近芯片本身。 */
@Composable
private fun CountPanel(counts: SensorCounts) {
    val colors = ToolboxTheme.colors
    val parts = counts.kinds.map { (kind, count) -> stringResource(kind.part, count) }
    val description = stringResource(R.string.sensorlist_count_description, counts.total, parts.joinToString("，"))
    InstrumentPanel(
        containerColor = Category.DEVICE.color.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        HeroReading(value = counts.total.toString(), unit = null, style = ToolboxTheme.typography.readingPanel)
        if (counts.kinds.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                counts.kinds.forEachIndexed { i, (kind, count) ->
                    // 个数很少的也留够写字的宽度
                    Column(
                        Modifier.weight((count.toFloat() / counts.total).coerceAtLeast(MIN_PART)),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(16.dp)
                                .background(colors.ink.copy(alpha = kind.shade), ToolboxTheme.shapes.pill),
                        )
                        Text(parts[i], style = ToolboxTheme.typography.label, color = colors.ink)
                    }
                }
            }
        }
    }
}

private const val MIN_PART = 0.24f

private val SensorKind.part: Int
    get() = when (this) {
        SensorKind.HARDWARE -> R.string.sensorlist_part_hardware
        SensorKind.COMPOSITE -> R.string.sensorlist_part_composite
        SensorKind.VENDOR -> R.string.sensorlist_part_vendor
        SensorKind.UNKNOWN -> R.string.sensorlist_part_unknown
    }

private val SensorKind.shade: Float
    get() = when (this) {
        SensorKind.HARDWARE -> 1f
        SensorKind.COMPOSITE -> 0.5f
        SensorKind.VENDOR -> 0.2f
        SensorKind.UNKNOWN -> 0.1f
    }

// ── 一行 ──

/** 一行：图标、名称、型号，右边是采样率。厂商传感器的名字常是一长串不带空格的 `xxx.sensor.yyy`，在「.」「_」后面断行。 */
@Composable
private fun SensorRow(entry: SensorEntry, title: String?, onClick: () -> Unit) = ListRow(
    title = TitleFit.breakable(SensorListLogic.displayName(entry, title)),
    caption = SensorListLogic.subtitle(entry, title),
    titleLines = 2,
    onClickLabel = stringResource(R.string.sensorlist_open_specs),
    onClick = onClick,
    leading = {
        Box(
            Modifier
                .size(38.dp)
                .background(Category.DEVICE.color.container, ToolboxTheme.shapes.pill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(entry.icon, contentDescription = null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(20.dp))
        }
    },
) {
    Text(rateText(entry.info), style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink, maxLines = 1, softWrap = false)
}

/** 数据源有自己的图标；它们的未校准、游戏版本用同一个，其余是芯片。 */
private val SensorEntry.icon: ImageVector
    get() = typeInfo?.dataSource?.icon ?: when (type) {
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> SourceIcons.Accelerometer
        Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> SourceIcons.Gyroscope
        Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> SourceIcons.MagneticField
        Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> SourceIcons.RotationVector
        Sensor.TYPE_STEP_DETECTOR -> SourceIcons.StepCounter
        else -> when (stringType) {
            SensorTypes.BACK_LIGHT, SensorTypes.BACK_CCT -> SourceIcons.Light
            SensorTypes.TOF -> SourceIcons.Proximity
            else -> SourceIcons.Sensor
        }
    }

/** 连续上报的写最高采样率，其余写上报方式。 */
@Composable
private fun rateText(info: SensorHardwareInfo): String {
    val hz = info.nominalRateHz?.let { DetailFormat.rate(it) }
    return if (hz != null) stringResource(R.string.sensorlist_rate_hz, hz) else stringResource(info.reportingMode.label)
}

// ── 点开一个 ──

/** 一个传感器的全部参数，下面「查看读数」进它的数据源页。[item] 为 null 时收起。 */
@Composable
private fun SpecSheet(item: SensorListItem?, titleOf: (SensorEntry) -> String?, onDismiss: () -> Unit, onReadings: (SourceKey) -> Unit) {
    // 收起的过程中还画着刚才那一个
    val shown = rememberLastNonNull(item) ?: return
    val accent = Category.DEVICE.color.container
    val title = titleOf(shown.entry)
    ToolSheet(
        visible = item != null,
        onDismiss = onDismiss,
        accentColor = accent,
        title = TitleFit.breakable(SensorListLogic.displayName(shown.entry, title)),
        closeContentDescription = stringResource(R.string.ui_close),
        contentGap = 12.dp,
    ) {
        val e = shown.entry
        // 标题写的就是型号时不再写一遍
        if (title != null && e.name.isNotBlank()) Spec(stringResource(R.string.sensorlist_detail_model) to e.name, Modifier.fillMaxWidth())
        val type = if (e.stringType.isBlank()) e.type.toString() else "${e.stringType}（${e.type}）"
        Spec(stringResource(R.string.sensorlist_detail_type) to type, Modifier.fillMaxWidth())
        specs(shown).chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { Spec(it, Modifier.weight(1f)) }
            }
        }
        SheetButton(
            text = stringResource(R.string.sensorlist_open_readings),
            onClick = { onReadings(e.key) },
            accentColor = accent,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Spec(spec: Pair<String, String>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(modifier.semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(spec.first, style = typography.label, color = colors.onInkSecondary)
        Text(TitleFit.breakable(spec.second), style = typography.bodyStrong, color = colors.onInk)
    }
}

/** 两列排的参数：项目名和值。量程、分辨率带上已知类型的单位；厂商填 0 的当没填，写「—」。 */
@Composable
private fun specs(item: SensorListItem): List<Pair<String, String>> {
    val e = item.entry
    val info = e.info
    val extras = item.extras
    val missing = stringResource(R.string.value_missing)
    val unit = e.typeInfo?.unit?.let { stringResource(it) }
    // 角度的「°」紧跟数字（「360°」）；其余单位和数字之间用不换行空格，不拆到两行
    fun declared(v: Float): String {
        val text = if (v > 0f) DetailFormat.hardware(v) else return missing
        return when (unit) {
            null -> text
            DEGREE -> "$text$unit"
            else -> "$text\u00A0$unit"
        }
    }
    val fastest = info.nominalRateHz?.let { DetailFormat.rate(it) }
    val slowest = extras?.maxDelayMicros?.takeIf { it > 0 }?.let { DetailFormat.rate(1_000_000f / it)?.removeSuffix(".0") }
    return listOf(
        stringResource(R.string.sensorlist_detail_vendor) to e.vendor.ifBlank { missing },
        stringResource(R.string.sensorlist_detail_kind) to
            stringResource(if (extras?.dynamic == true) R.string.sensorlist_tag_dynamic else e.kind.label),
        stringResource(R.string.sensorlist_detail_range) to declared(info.maximumRange),
        stringResource(R.string.sensorlist_detail_resolution) to declared(info.resolution),
        stringResource(R.string.sensorlist_detail_rate) to when {
            fastest == null -> missing
            slowest == null || slowest == fastest -> stringResource(R.string.sensorlist_rate_hz, fastest)
            else -> stringResource(R.string.sensorlist_rate_range, slowest, fastest)
        },
        stringResource(R.string.sensorlist_detail_reporting) to stringResource(e.reportingMode.label),
        stringResource(R.string.sensorlist_detail_power) to
            if (info.powerMilliAmps > 0f) stringResource(R.string.sensorlist_detail_power_value, DetailFormat.hardware(info.powerMilliAmps)) else missing,
        stringResource(R.string.sensorlist_detail_fifo) to when {
            extras == null -> missing
            extras.fifoMax <= 0 -> stringResource(R.string.sensorlist_detail_fifo_none)
            else -> stringResource(R.string.sensorlist_detail_fifo_count, extras.fifoMax)
        },
        stringResource(R.string.sensorlist_detail_wakeup) to stringResource(e.wakeLabel),
        stringResource(R.string.sensorlist_detail_version) to info.version.toString(),
    )
}

private const val DEGREE = "°"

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

private fun previewSource(id: DataSourceId, name: String, vendor: String, mode: ReportingMode = ReportingMode.CONTINUOUS, minDelay: Int = 2_500) =
    previewEntry(checkNotNull(SensorTypes.typeOf(id)), name, vendor, SourceKey.Builtin(id), mode, minDelay, variant = true)

private val previewItems = listOf(
    previewSource(DataSourceId.ACCELEROMETER, "LSM6DSO Accelerometer Non-wakeup", "STMicro"),
    previewSource(DataSourceId.GYROSCOPE, "LSM6DSO Gyroscope Non-wakeup", "STMicro"),
    previewSource(DataSourceId.MAGNETIC_FIELD, "AK09918 Magnetometer", "AKM", minDelay = 10_000),
    previewSource(DataSourceId.LIGHT, "TCS3701 Ambient Light Sensor", "ams", ReportingMode.ON_CHANGE, 0),
    previewSource(DataSourceId.PROXIMITY, "TCS3701 Proximity Sensor", "ams", ReportingMode.ON_CHANGE, 0),
    previewSource(DataSourceId.PRESSURE, "LPS22HH Pressure Sensor", "STMicro", minDelay = 40_000),
    previewSource(DataSourceId.GRAVITY, "Gravity", "QTI", minDelay = 5_000),
    previewSource(DataSourceId.ROTATION_VECTOR, "Rotation Vector", "QTI", minDelay = 5_000),
    previewEntry(65_571, "qti.sensor.amd_lite Wakeup", "Qualcomm", SourceKey.Sensor(65_571, "amd", "Qualcomm", true), ReportingMode.ON_CHANGE, 0, wake = true),
    previewEntry(65_600, "pickup", "", SourceKey.Sensor(65_600, "pickup", "", true), ReportingMode.ONE_SHOT, -1, wake = true),
).mapIndexed { i, e -> SensorListItem(e, SensorExtras(1_000_000, 300, 10_000, dynamic = false), i) }

@Composable
private fun SensorListPreviewFrame(
    query: String = "",
    items: List<SensorListItem> = previewItems,
    export: SensorExportState = SensorExportState.Idle,
    open: Int? = null,
) {
    ToolboxTheme(reducedMotion = true) {
        SensorListScreen(
            counts = SensorListLogic.counts(items.map { it.entry }),
            items = items,
            query = query,
            export = export,
            onBack = {},
            onQuery = {},
            onSensor = {},
            onExport = {},
            initialOpen = open,
        )
    }
}

@Preview(name = "传感器列表", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListPreview() = SensorListPreviewFrame()

@Preview(name = "传感器列表 · 点开一个", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListOpenPreview() = SensorListPreviewFrame(open = 0)

@Preview(name = "传感器列表 · 点开厂商私有的", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListVendorPreview() = SensorListPreviewFrame(open = 8)

@Preview(name = "传感器列表 · 搜索", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListSearchPreview() = SensorListPreviewFrame(query = "ams", export = SensorExportState.Failed)

@Preview(name = "传感器列表 · 搜不到", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListNoMatchPreview() = SensorListPreviewFrame(query = "zzz")

@Preview(name = "传感器列表 · 窄屏大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun SensorListLargeFontPreview() = SensorListPreviewFrame()

@Preview(name = "传感器列表 · 没有", widthDp = 390, heightDp = 844)
@Composable
private fun SensorListEmptyPreview() = SensorListPreviewFrame(items = emptyList())
