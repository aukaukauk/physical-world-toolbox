package dev.toolbox.ui.components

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard
import kotlin.math.ceil
import kotlin.math.sin

/**
 * 数据源列表的一行（v2 首页「数据源」页签）：白底、圆角 18、左右内边距 16、最低 48 高，整行可点。
 * 从左到右：分类色圆点（或图标）、名称、迷你曲线、读数 + 单位。
 *
 * - [value] 是 lambda：读数每秒变很多次，只有这一行里显示读数的那一小块重组。
 * - [sparkline] 一般是 `{ Sparkline(buffer) }`；为 null 时不占位置（例如厂商私有这种计数型数据源）。
 * - [icon] 为 null 时是原型的 10 dp 圆点；给了图标时画在 28 dp 的分类色圆里（图标 18 dp）。
 * - 名称优先：放了迷你曲线以后名称放不下一行时（窄屏大字），这一行不画曲线，见 [DataSourceRowLayout]。
 *   名称还是放不下时换行，各行长度平均（[headingLineBreak]）。读数一栏保持右对齐，宽度只增不减，数字位数变了也不挤动名称。
 *
 * 不可点的数据源（这一轮不接的）用另一个重载 `DataSourceRow(name, statusLabel, dotColor)`。
 *
 * @param dotColor 所属分类的 `container`。
 * @param unit 单位，没有就传 null；单位一栏固定 44 宽，各行的数字右边对齐。
 * @param sharedKey 点开的数据源页的路由（`Routes.dataSource(key)`）：页面从这一行展开、关闭时收回来。
 */
@Composable
fun DataSourceRow(
    name: String,
    value: () -> String,
    unit: String?,
    dotColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    sparkline: (@Composable () -> Unit)? = null,
    sharedKey: String? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val nameStyle = typography.segment.headingLineBreak()
    val nameEm = with(LocalDensity.current) { nameStyle.fontSize.toPx() }
    val gap = with(LocalDensity.current) { RowGap.roundToPx() }
    // 读数一栏见过的最宽宽度：只增不减，读数位数变化时名称和曲线不跟着跳
    val valueWidth = remember { IntArray(1) }
    Layout(
        contents = listOf<@Composable () -> Unit>(
            { SourceDot(icon, dotColor) },
            { Text(name, style = nameStyle, color = colors.ink) },
            { sparkline?.invoke() },
            {
                Row(
                    modifier = Modifier.widthIn(min = 98.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                ) {
                    RowValue(value, Modifier.alignByBaseline())
                    Text(
                        text = unit.orEmpty(),
                        style = typography.label,
                        color = colors.inkSecondary,
                        modifier = Modifier
                            .widthIn(min = 44.dp)
                            .alignByBaseline(),
                    )
                }
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .sharedCard(sharedKey, ToolboxTheme.shapes.row)
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .background(colors.card)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) { (leadingSlot, nameSlot, sparkSlot, valueSlot), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leading = leadingSlot.single().measure(loose)
        val valueMeasured = valueSlot.single().measure(loose.copy(minWidth = valueWidth[0].coerceAtMost(loose.maxWidth)))
        valueWidth[0] = maxOf(valueWidth[0], valueMeasured.width)
        val spark = sparkSlot.firstOrNull()?.let { m ->
            val sparkWidth = m.maxIntrinsicWidth(constraints.maxHeight)
            val fits = !constraints.hasBoundedWidth || DataSourceRowLayout.showSparkline(
                width = constraints.maxWidth,
                leading = leading.width,
                value = valueMeasured.width,
                sparkline = sparkWidth,
                gap = gap,
                nameNeed = DataSourceRowLayout.nameNeed(nameSlot.single().maxIntrinsicWidth(Constraints.Infinity), nameEm),
            )
            // 放不下也照样测量，只是不摆放：卡片展开动画会先做一遍 lookahead 测量，两遍对「放不放得下」
            // 的判断可能不一样；只在一遍里测量，另一遍摆放时就会崩（LookaheadDelegate has not been measured）。
            m.measure(loose).takeIf { fits }
        }
        val used = leading.width + valueMeasured.width + 2 * gap + (spark?.let { it.width + gap } ?: 0)
        val nameMax = if (constraints.hasBoundedWidth) (constraints.maxWidth - used).coerceAtLeast(0) else Constraints.Infinity
        val namePlaceable = nameSlot.single().measure(Constraints(maxWidth = nameMax, maxHeight = loose.maxHeight))
        // 名称一栏占满剩下的宽度（同 Row 里的 weight(1f)），曲线和读数靠右
        val nameSlotWidth = if (constraints.hasBoundedWidth) nameMax else namePlaceable.width
        val width = (used + nameSlotWidth).coerceIn(constraints.minWidth, constraints.maxWidth)
        val parts = listOfNotNull(leading, namePlaceable, spark, valueMeasured)
        val rowHeight = parts.maxOf { it.height }.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, rowHeight) {
            fun Placeable.placeAt(x: Int) = place(x, (rowHeight - height) / 2)
            leading.placeAt(0)
            namePlaceable.placeAt(leading.width + gap)
            val valueX = width - valueMeasured.width
            spark?.placeAt(valueX - gap - spark.width)
            valueMeasured.placeAt(valueX)
        }
    }
}

/**
 * 不可点的数据源行（这一轮不接的数据源）：和工具卡的「待做」一个样子，浅灰（track）底、
 * 圆点 / 图标、名称、右边白底小标签写明状态（「待做」），没有读数和曲线，没有点击和按下反馈。
 * 读屏把整行合成一项念。尺寸和可点的 [DataSourceRow] 一样。
 *
 * @param statusLabel 状态标签上的字，从 strings.xml 取。
 */
@Composable
fun DataSourceRow(
    name: String,
    statusLabel: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val colors = ToolboxTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.row)
            .background(colors.track)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(RowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceDot(icon, dotColor)
        Text(
            text = name,
            style = ToolboxTheme.typography.segment.headingLineBreak(),
            color = colors.ink,
            modifier = Modifier.weight(1f),
        )
        StatusTag(statusLabel)
    }
}

/**
 * [DataSourceRow] 什么时候画迷你曲线。纯函数，单元测试覆盖。单位都是像素。
 *
 * 一行从左到右是圆点、名称、曲线、读数，中间三处间距；名称拿剩下的宽度。曲线是装饰，名称是内容：
 * 放了曲线以后名称放不下（窄屏、大字体）就不画曲线。
 */
internal object DataSourceRowLayout {

    /**
     * 名称至少要这么多个字宽。比这长的名称本来就要换行，不必为它去掉曲线；
     * 这么宽时平均分行，两行各有三个字以上。
     */
    const val NAME_MIN_EMS = 6f

    /** 名称需要的宽度：一行放得下就要一行的宽度，最多 [NAME_MIN_EMS] 个字。 */
    fun nameNeed(nameWidth: Int, em: Float): Int = minOf(nameWidth, ceil(NAME_MIN_EMS * em).toInt())

    fun showSparkline(width: Int, leading: Int, value: Int, sparkline: Int, gap: Int, nameNeed: Int): Boolean =
        width - leading - value - sparkline - 3 * gap >= nameNeed
}

/** 圆点和名称、名称和曲线、曲线和读数之间的距离。 */
private val RowGap = 10.dp

/** 10 dp 分类色圆点；给了图标时是 28 dp 分类色圆里一个 18 dp 线条图标。装饰，读屏跳过。 */
@Composable
private fun SourceDot(icon: ImageVector?, color: Color) {
    if (icon != null) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(color),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(18.dp))
        }
    } else {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
    }
}

/** 单独一个重组范围：读数变化时只重组这里，不重组整行。 */
@Composable
private fun RowValue(value: () -> String, modifier: Modifier) {
    NumericText(
        text = value(),
        style = ToolboxTheme.typography.readingRow,
        color = ToolboxTheme.colors.ink,
        modifier = modifier,
        autoShrink = false,
    )
}

/**
 * 记录列表的一行（v2 首页「记录」页签）：白底、圆角 22、内边距 12 / 14。
 * 左边 44 dp 的分类色方块（圆角 14），中间工具名（15 / 800）和「时间 · 摘要」（12 / 600 次要文字），右边时长。
 *
 * @param color 记录所属工具的分类色 `container`。
 * @param duration 已格式化的时长，例如「2:13」。
 */
@Composable
fun RecordRow(
    title: String,
    subtitle: String,
    duration: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(ToolboxTheme.shapes.swatch).background(color))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = typography.secondaryButton.headingLineBreak(), color = colors.ink)
            Text(subtitle, style = typography.label, color = colors.inkSecondary)
        }
        NumericText(duration, style = typography.readingInline, color = colors.ink, autoShrink = false)
    }
}

/**
 * 记录页的头部：左边「N 条记录 · 占用 X」（13 / 700 次要文字），右边一个小号按钮（「全部导出 CSV」）。
 * 窄屏大字时按钮换到下一行。
 *
 * @param action 按钮文字；为 null 时不显示按钮（例如没有记录时）。
 */
@Composable
fun RecordsHeader(
    summary: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: () -> Unit = {},
    actionEnabled: Boolean = true,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            summary,
            style = ToolboxTheme.typography.sectionLabel.headingLineBreak(),
            color = ToolboxTheme.colors.inkSecondary,
            modifier = Modifier.semantics { heading() },
        )
        if (action != null) SmallPillButton(action, onAction, enabled = actionEnabled)
    }
}

/**
 * 空状态（记录页还没有记录；也可以给别的空列表用）：白卡片、圆角 28，居中一个 track 色圆底的图标、
 * 标题（16 / 800）和一段说明（13 / 400 次要文字）。v2 稿里没有画空状态，这是按同一套语言补的。
 *
 * @param action 可选的一个按钮（例如「去工具页」），用 [SmallPillButton]，浅灰底。
 */
@Composable
fun EmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = ToolboxIcons.NavRecords,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(colors.track),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(26.dp))
        }
        Text(
            title,
            style = typography.cardTitle.headingLineBreak(),
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(message, style = typography.note, color = colors.inkSecondary, textAlign = TextAlign.Center)
        if (action != null) SmallPillButton(action, onAction, containerColor = colors.track)
    }
}

@Preview(name = "列表行", widthDp = 390, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "列表行 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun ListRowsPreview() {
    ToolboxTheme(reducedMotion = true) {
        val c = ToolboxTheme.categories
        val spark = remember { List(16) { 9.81f + 0.04f * sin(it * 0.9f) } }
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DataSourceRow("加速度计", { "9.81" }, "m/s²", c.motion.container, {}, sparkline = { Sparkline(spark) })
            DataSourceRow("麦克风", { "−41.6" }, "dBFS", c.sound.container, {}, icon = SourceIcons.Microphone, sparkline = { Sparkline(spark) })
            DataSourceRow("厂商私有", { "3" }, "个", c.device.container, {})
            DataSourceRow("线性加速度", { "1005.0" }, "hPa", c.position.container, {}, icon = SourceIcons.Sensor, sparkline = { Sparkline(spark) })
            DataSourceRow("GNSS 观测量", "待做", c.position.container, icon = SourceIcons.Sensor)
            RecordsHeader("12 条记录 · 占用 3.4 MB", action = "全部导出 CSV")
            RecordRow("声级计", "今天 14:20 · 平均 52.4 dB", "2:13", c.sound.container, {})
            RecordRow("气压趋势", "11 月 30 日 · 1009–1014 hPa", "6:02:00", c.position.container, {})
            EmptyState("还没有记录", "在工具页点「录制」，记录会出现在这里，可以导出成 CSV。")
        }
    }
}
