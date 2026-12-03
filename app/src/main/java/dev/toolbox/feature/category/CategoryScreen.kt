package dev.toolbox.feature.category

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.stub.StubScaffold

/** 分类页入口。签名固定，导航图直接调用。 */
@Composable
fun CategoryRoute(category: Category, nav: AppNavigator) {
    val vm = appViewModel(key = category.name) { CategoryViewModel(category, it.catalog, it.hardware) }
    val state by vm.state.collectAsStateWithLifecycle()
    CategoryScreen(state, onBack = nav::back, onTool = nav::openTool)
}

@Composable
fun CategoryScreen(
    state: CategoryUiState,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
) {
    StubScaffold(title = stringResource(state.category.title), onBack = onBack) {
        Text(stringResource(R.string.category_tool_count, state.toolCount))
        state.columns.forEach { (direction, cards) ->
            if (state.category.hasEmitColumn) {
                Text(stringResource(direction.title), style = MaterialTheme.typography.titleLarge)
            }
            cards.forEach { card ->
                val todo = if (!card.tool.implemented) stringResource(R.string.category_todo) else null
                val unsupported = if (!card.supported) stringResource(R.string.category_unsupported) else null
                val permissions = card.tool.permissions.map { stringResource(it.label) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (card.enabled) 1f else 0.45f)
                        .clickable(enabled = card.enabled) { onTool(card.tool.id) }
                        .padding(vertical = 10.dp),
                ) {
                    Text(stringResource(card.tool.name), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(card.tool.blurb), style = MaterialTheme.typography.bodyMedium)
                    val extra = listOfNotNull(
                        todo,
                        unsupported,
                        permissions.takeIf { it.isNotEmpty() }?.joinToString("、"),
                    )
                    if (extra.isNotEmpty()) {
                        Text(extra.joinToString(" · "), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CategoryScreenPreview() {
    val vm = CategoryViewModel(Category.SOUND, ToolCatalog, HardwareInventory.EVERYTHING)
    CategoryScreen(vm.state.value, onBack = {}, onTool = {})
}
