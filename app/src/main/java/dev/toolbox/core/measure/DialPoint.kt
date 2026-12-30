package dev.toolbox.core.measure

/** 仪表的二维坐标，单位和正方向由各表盘定义。轨迹每帧求值，两个分量直接存为 Float。 */
data class DialPoint(val x: Float, val y: Float)
