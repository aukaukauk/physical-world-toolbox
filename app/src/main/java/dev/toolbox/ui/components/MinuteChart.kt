package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme

/** [MinuteChartCard] 的缓冲：60 秒每秒一个点，加上断点的余量。 */
fun minuteBuffer() = TimeSeriesBuffer(capacity = 128)

/**
 * 最近 60 秒的曲线卡，蓝牙、蜂窝、Wi‑Fi 测距共用：纵轴的刻度写在图上，横轴两端写在图下面，不另写标题。
 * 还没有点时留着同样大的空白。
 *
 * @param unit 纵轴是什么、单位是什么，写在横轴中间；页面上已经看得出来的不写。
 */
@Composable
fun MinuteChartCard(
    data: TimeSeriesBuffer,
    description: String,
    range: ChartRange,
    yLabels: (Float) -> String,
    height: Dp = 110.dp,
    unit: String? = null,
    referenceLines: List<Float> = emptyList(),
) = ControlCard {
    TimeSeriesChart(
        data = data,
        lines = listOf(ChartLines.primary),
        contentDescription = description,
        windowMillis = MINUTE_MILLIS,
        range = range,
        referenceLines = referenceLines,
        yLabels = yLabels,
        height = height,
    )
    Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.SpaceBetween) {
        listOfNotNull(stringResource(R.string.ui_minute_ago), unit, stringResource(R.string.ui_now)).forEach {
            NumericText(it, style = ToolboxTheme.typography.numericAxis, color = ToolboxTheme.colors.inkSecondary)
        }
    }
}

private const val MINUTE_MILLIS = 60_000L
