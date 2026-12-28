package dev.toolbox.feature.datasource

import dev.toolbox.ui.GaugeMath

/**
 * 一份页面状态画出来的样子：写在屏幕上的那些数字，和小仪表的位置。
 *
 * 读数每秒来几十次，手机放着不动时变的多半是显示不出来的末几位。和上一次交给界面的比，字一个没变、小仪表也没挪到
 * 看得出来的地步，就不用再叫醒界面。录制、导出和图表都在这之前拿到每一条读数，不受影响。
 *
 * 只在拼状态的那一个协程里用。
 */
internal class SensorPicture(val state: SensorDetailUiState) {

    private val numbers: List<String?> by lazy(LazyThreadSafetyMode.NONE) { shownNumbers(state) }
    private val gauge: FloatArray? by lazy(LazyThreadSafetyMode.NONE) { state.panelValues?.toFloatArray() }

    /** 换成 [other] 画出来看不出区别。比的总是已经画着的那一份，所以一点点挪远了还是会更新。 */
    fun looksLike(other: SensorPicture): Boolean {
        val a = state
        val b = other.state
        if (a.reading?.values?.size != b.reading?.values?.size) return false
        // 除了读数以外的部分：原因、在不在等、硬件信息（采样率、精度）
        if (a.copy(reading = b.reading, panel = b.panel) != b) return false
        if (a.reading?.values == b.reading?.values && a.panel == b.panel) return true
        if (numbers != other.numbers) return false
        // 一个分量一行的没有小仪表
        return a.layout.chart == ChartKind.LANES || GaugeMath.looksSame(a.gauge, gauge, other.gauge, HEAD_GAUGE_DP)
    }
}

/** 主区里的小仪表多大，dp。 */
internal const val HEAD_GAUGE_DP = 76f

/**
 * 页面上跟着读数变的全部数字，已经写成文字：一个分量一行的是各行的值；其余是大读数、下面几张小卡，再加资料卡里的分量。
 * 按住图表时显示的是那一刻的值，不在这里。
 */
internal fun shownNumbers(state: SensorDetailUiState): List<String?> {
    val layout = state.layout
    val values = state.reading?.values ?: return emptyList()
    if (layout.chart == ChartKind.LANES) return values.take(SensorLayouts.MAX_LANES).map(DetailFormat::smart)
    val panel = state.panelValues.orEmpty()
    return buildList {
        add(panelValue(layout, panel)?.let { DetailFormat.value(it, layout.number) })
        for (i in layout.axisLabels.indices) add(panel.getOrNull(i)?.let { DetailFormat.signed(it, layout.number) })
        if (hasExtras(layout)) extraValues(layout, values).forEach { add(extraNumber(layout, it)) }
    }
}

/** 资料卡里一个分量的数字，不带单位；非有限值为 null。和主读数同一个单位时小数位也一样，别的按它自己的单位。 */
internal fun extraNumber(layout: SensorLayout, extra: ExtraValue): String? =
    DetailFormat.value(extra.value, if (extra.unit == layout.unit) layout.number else SensorLayouts.numberFor(extra.unit))
