package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 分段切换：浅灰底槽里两到三个等宽的胶囊，选中的一格是深底白字。
 * 原型里用于首页「工具 / 数据源」和指南针「磁北 / 真北」。
 *
 * 每一格的可点击区域是整格（含底槽的 4 dp 内边距），高 48 dp；胶囊本身 40 dp 高。
 * 大字体下胶囊随文字长高，文字可以换行，不会被截断。
 *
 * 选一个参数值（ISO、光源）用同一画法的 [OptionGroup]：字小一号，读屏角色是单选按钮而不是 Tab。
 *
 * @param labels 每一格的文字，从 strings.xml 取。
 * @param selectedIndex 当前选中的格。
 * @param onSelect 点了某一格；点已选中的格也会回调，由调用方决定是否忽略。
 * @param disabledIndices 不可点的格，文字变淡，没有按下反馈，读屏会念「已停用」。
 */
@Composable
fun SegmentedToggle(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    disabledIndices: Set<Int> = emptySet(),
) {
    SegmentRow(
        labels = labels,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        disabledIndices = disabledIndices,
        textStyle = ToolboxTheme.typography.segment,
        role = Role.Tab,
        hapticOrigin = "SegmentedToggle",
    )
}

@Preview(name = "分段切换", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun SegmentedTogglePreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            var a by remember { mutableIntStateOf(0) }
            SegmentedToggle(listOf("工具", "数据源"), a, { a = it })
            SegmentedToggle(listOf("磁北", "真北"), 0, {}, disabledIndices = setOf(1))
        }
    }
}
