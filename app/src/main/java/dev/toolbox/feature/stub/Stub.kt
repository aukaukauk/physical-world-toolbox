package dev.toolbox.feature.stub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading

/*
 * 占位页面共用的小零件。只给第 2 步的占位页面用；各页面换成正式实现后不要再引用，
 * 全部换完后删掉整个 feature/stub 包和 strings_stub.xml。
 */

/** 一个传感器的原始读数，界面用的纯数据。 */
data class RawSensorUi(
    val source: DataSourceId,
    val values: List<Float>,
    val accuracy: SensorAccuracy,
    val sampleRateHz: Float?,
)

fun SensorReading.toRawUi(source: DataSourceId) =
    RawSensorUi(source, values.toList(), accuracy, sampleRateHz)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StubScaffold(
    title: String,
    onBack: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    // 不引入图标库，占位页用文字按钮
                    if (onBack != null) {
                        TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.stub_badge),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outline,
            )
            content()
        }
    }
}

/** 一个传感器的原始读数块：标题、各分量、精度、实测采样率。 */
@Composable
fun RawSensorBlock(ui: RawSensorUi?, source: DataSourceId) {
    Text(stringResource(source.title), style = MaterialTheme.typography.titleMedium)
    if (ui == null) {
        Text(stringResource(R.string.stub_no_reading))
        return
    }
    val unit = source.unit?.let { stringResource(it) }.orEmpty()
    ui.values.forEachIndexed { i, v ->
        Text("[$i] ${"%.3f".format(v)} $unit", style = MaterialTheme.typography.bodyLarge)
    }
    Text(stringResource(R.string.stub_accuracy, stringResource(ui.accuracy.label)))
    Text(
        stringResource(
            R.string.stub_sample_rate,
            ui.sampleRateHz?.let { "%.1f".format(it) } ?: stringResource(R.string.value_missing),
        ),
    )
}
