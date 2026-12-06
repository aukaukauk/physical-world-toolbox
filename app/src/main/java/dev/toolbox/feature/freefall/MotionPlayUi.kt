package dev.toolbox.feature.freefall

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.WordFit
import dev.toolbox.ui.theme.ToolboxTheme

// 运动分类里「开始 → 做动作 → 出结果」这几页共用的小件：本机不支持面板、传感器出错面板、结果历史卡。
// 都画成运动分类色，别的包直接 import。

/** 本机没有要用的传感器：分类色块里一个状态标签加一句说明，占主读数区的位置。 */
@Composable
internal fun MotionUnsupportedPanel(chip: String, text: String) {
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = Category.MOTION.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(chip)
        Text(text, style = typography.bodyStrong, color = ToolboxTheme.colors.ink)
    }
}

/** 测量中传感器读不到数：一句原因加「重试」，占主读数区的位置。 */
@Composable
internal fun MotionSensorFailurePanel(text: String, retryLabel: String, onRetry: () -> Unit) {
    InstrumentPanel(containerColor = Category.MOTION.color.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(
            text,
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(text = retryLabel, onClick = onRetry, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * 历史卡里的一行：左边编号一类的小字，右边结果。左边的标签可以换行，右边的结果总是完整显示。
 *
 * @property key 行的身份（一般是编号），只用来在增删时认出同一行。
 * @property detail 标签下面再写一行小字（例如几个骰子各自的点数），太长时换行；没有时为 null。
 */
internal data class HistoryRow(val key: Any, val label: String, val value: String, val detail: String? = null)

/**
 * 结果历史：白卡片，最新的在前，最多画 [HISTORY_ROWS] 行，多的写一句 [moreText]。
 * 调用方只需给前 [HISTORY_ROWS] 行（每行都要取字符串，画不出来的不必取），[total] 是总条数。
 * 多一条、清空时卡片高度平滑过渡（只动卡片高度，不做逐行动画）。
 *
 * @param trailing 标题右边的小字（例如总数）；没有时为 null。
 */
@Composable
internal fun ResultHistoryCard(
    title: String,
    emptyText: String,
    rows: List<HistoryRow>,
    total: Int,
    moreText: @Composable (Int) -> String,
    trailing: String? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val labelStyle = typography.numericLabel
    // 标签里一段不可断的长数字（「−1000000000」）比左边一栏还宽时整段缩小，不从数字中间断开
    val labelFit = remember(labelStyle.fontSize) { WordFit(minFontSize = LabelMinFontSize, maxFontSize = labelStyle.fontSize) }
    ControlCard(
        title = title,
        modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
        trailing = trailing?.let { text -> { NumericText(text, style = typography.numericLabel, color = colors.inkSecondary) } },
    ) {
        if (rows.isEmpty()) {
            Text(emptyText, style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        Column {
            rows.take(HISTORY_ROWS).forEach { row ->
                key(row.key) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(colors.background),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val detail = row.detail
                        // 左边占剩下的宽度：右边的结果先量，再长的标签、明细也只会换行，挤不掉结果
                        val labelModifier = Modifier
                            .weight(1f)
                            .padding(top = 6.dp, end = 12.dp, bottom = 6.dp)
                        if (detail == null) {
                            Text(row.label, style = labelStyle, color = colors.inkSecondary, autoSize = labelFit, modifier = labelModifier)
                        } else {
                            Column(labelModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(row.label, style = labelStyle, color = colors.inkSecondary, autoSize = labelFit)
                                Text(detail, style = typography.numericCaption, color = colors.inkSecondary)
                            }
                        }
                        NumericText(row.value, style = typography.readingInline, color = colors.ink)
                    }
                }
            }
        }
        val shown = minOf(rows.size, HISTORY_ROWS)
        if (total > shown) {
            Text(moreText(total - shown), style = typography.label, color = colors.inkSecondary)
        }
    }
}

/** 历史卡标签整段放不下时最小缩到多大。 */
private val LabelMinFontSize = 10.sp

/** 历史卡最多画几行。 */
internal const val HISTORY_ROWS = 6
