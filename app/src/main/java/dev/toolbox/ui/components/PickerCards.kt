package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 点开来选的一项：名称、全部选项和现在选的是哪个。 */
class PickerItem(
    val label: String,
    val labels: List<String>,
    val selectedIndex: Int,
    val onSelect: (Int) -> Unit,
)

/**
 * 几张并排的白卡，每张上面是名称、下面是现在选的，点开 [PickerSheet] 选。
 *
 * 一页有两三项互不相干的类别要选时用，免得几条一样的开关上下叠着；有大小顺序的量用 [SliderRow]，只有一项时用 [OptionLine]。
 *
 * @param items 为 null 的那一格空着：几排卡片少一张时，剩下的不变宽。
 * @param onOpen 点了第几张。
 */
@Composable
fun PickerCards(items: List<PickerItem?>, onOpen: (Int) -> Unit, modifier: Modifier = Modifier) {
    val action = stringResource(R.string.ui_pick)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        items.forEachIndexed { index, item ->
            if (item == null) Spacer(Modifier.weight(1f)) else Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                ReadingCard(
                    label = item.label,
                    value = item.labels[item.selectedIndex],
                    modifier = Modifier.fillMaxWidth().heightIn(min = CardMinHeight),
                    size = ReadingCardSize.Small,
                    numeric = false,
                    onClick = { onOpen(index) },
                    onClickLabel = action,
                    // 换了选项时淡出淡入，不是当数字直接换
                    valueKind = item.selectedIndex,
                )
                Icon(
                    ToolboxIcons.Back,
                    contentDescription = null,
                    tint = ToolboxTheme.colors.inkSecondary,
                    modifier = Modifier.padding(end = 12.dp).size(14.dp).rotate(-90f),
                )
            }
        }
    }
}

/** 汉字比拉丁字母高一点，按汉字的高度留好，「M」和「普通」并排时两张卡一样高。 */
private val CardMinHeight = 74.dp

/** [PickerCards] 点开的卡片：选项两个一排（正好三个时一排），选了就关上。[item] 为 null 时收起。放在页面的 overlay 里。 */
@Composable
fun PickerSheet(item: PickerItem?, onDismiss: () -> Unit, accentColor: Color) {
    // 收起的过程中还画着刚才那一项
    val shown = rememberLastNonNull(item) ?: return
    ToolSheet(
        visible = item != null,
        onDismiss = onDismiss,
        accentColor = accentColor,
        title = shown.label,
        closeContentDescription = stringResource(R.string.ui_close),
        contentGap = ToolboxDimens.GridGap,
    ) {
        val columns = if (shown.labels.size == 3) 3 else 2
        shown.labels.indices.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                row.forEach { index ->
                    val on = index == shown.selectedIndex
                    SheetButton(
                        text = shown.labels[index],
                        onClick = {
                            shown.onSelect(index)
                            onDismiss()
                        },
                        accentColor = accentColor,
                        primary = on,
                        modifier = Modifier.weight(1f).semantics { selected = on },
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Preview(name = "并排卡片和点开的选项", widthDp = 390, heightDp = 640)
@Composable
private fun PickerCardsPreview() = ToolboxTheme(reducedMotion = true) {
    val grouping = PickerItem("分组", listOf("不分组", "来历", "厂商", "上报方式"), 0) {}
    val security = PickerItem("加密", listOf("WPA", "WEP", "无密码"), 2) {}
    val network = PickerItem("网络", listOf("普通", "隐藏"), 0) {}
    val level = PickerItem("纠错", listOf("L", "M", "Q", "H"), 1) {}
    Box(Modifier.fillMaxSize().background(ToolboxTheme.colors.background)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PickerCards(listOf(grouping, network), onOpen = {})
            PickerCards(listOf(security, network, level), onOpen = {})
        }
        PickerSheet(grouping, onDismiss = {}, accentColor = Category.DEVICE.color.container)
    }
}
