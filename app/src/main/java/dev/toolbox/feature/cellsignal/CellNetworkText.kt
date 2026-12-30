package dev.toolbox.feature.cellsignal

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.ui.cellModeLabel

/** 「网络」一格写什么。 */
@Composable
internal fun networkText(network: DataNetwork): String = when (network) {
    is DataNetwork.ByRat -> stringResource(ratLabel(network.rat))
    is DataNetwork.ByMode -> stringResource(cellModeLabel(network.mode))
}
