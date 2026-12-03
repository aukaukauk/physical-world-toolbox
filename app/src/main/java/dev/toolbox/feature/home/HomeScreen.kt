package dev.toolbox.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.stub.StubScaffold

/** 首页入口。签名固定，导航图直接调用。 */
@Composable
fun HomeRoute(nav: AppNavigator) {
    val vm = appViewModel { HomeViewModel(it.catalog, it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    HomeScreen(state, onCategory = nav::openCategory, onSource = nav::openDataSource)
}

@Composable
fun HomeScreen(
    state: HomeUiState,
    onCategory: (Category) -> Unit,
    onSource: (DataSourceId) -> Unit,
) {
    StubScaffold(title = stringResource(R.string.app_name), onBack = null) {
        Text(stringResource(R.string.home_tools), style = MaterialTheme.typography.titleLarge)
        state.categories.forEach { tile ->
            Text(
                stringResource(R.string.home_category_row, stringResource(tile.category.title), tile.toolCount),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCategory(tile.category) }
                    .padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        HorizontalDivider()
        Text(stringResource(R.string.home_sources), style = MaterialTheme.typography.titleLarge)
        state.sources.forEach { row ->
            val value = row.value?.let { "%.2f".format(it) } ?: stringResource(R.string.value_missing)
            val unit = row.source.unit?.let { stringResource(it) }.orEmpty()
            Text(
                "${stringResource(row.source.title)}　$value $unit",
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSource(row.source) }
                    .padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenPreview() {
    HomeScreen(
        HomeUiState(
            categories = Category.entries.map { CategoryTile(it, 5) },
            sources = listOf(SourceRow(DataSourceId.LIGHT, 318f), SourceRow(DataSourceId.MICROPHONE, null)),
        ),
        onCategory = {},
        onSource = {},
    )
}
