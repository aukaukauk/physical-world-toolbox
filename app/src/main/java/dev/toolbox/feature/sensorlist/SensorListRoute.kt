package dev.toolbox.feature.sensorlist

import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.core.appViewModel
import dev.toolbox.core.nav.AppNavigator

/** 全传感器列表的入口。签名固定，导航图直接调用。 */
@Composable
fun SensorListRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { SensorListViewModel(it.hardware, appContext.getSystemService(SensorManager::class.java)) }
    val items by vm.items.collectAsStateWithLifecycle()
    val options by vm.options.collectAsStateWithLifecycle()
    val exportHint by vm.exportHint.collectAsStateWithLifecycle()
    SensorListScreen(
        counts = vm.counts,
        items = items,
        options = options,
        exportHint = exportHint,
        onBack = nav::back,
        onQuery = vm::setQuery,
        onGrouping = vm::setGrouping,
        onSort = vm::setSort,
        onToggleDetails = vm::toggleDetails,
        onSensor = nav::openDataSource,
        onExport = vm::onExport,
    )
}
