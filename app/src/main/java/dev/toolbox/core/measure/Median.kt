package dev.toolbox.core.measure

/** 中位数，偶数个时取中间两个的平均；空的为 null。 */
fun median(values: Collection<Double>): Double? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
}

/** 整数的中位数，偶数个时取中间两个的平均，小数部分舍去；空的为 null。 */
fun median(values: Collection<Long>): Long? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
}
