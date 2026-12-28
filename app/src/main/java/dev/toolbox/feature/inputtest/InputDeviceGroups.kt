package dev.toolbox.feature.inputtest

/** 一台真实的设备：页面上显示的 [info]，和系统给它报的全部设备号 [ids]（含 [info] 自己的）。 */
data class DeviceGroup(val info: InputDeviceInfo, val ids: Set<Int>)

/**
 * 把系统列出的输入设备并成一台一台真实的设备。
 *
 * 一把键盘常报成好几个输入设备（普通按键、全键无冲、多媒体键各一个），名字、VID 和 PID 都一样，
 * 分开列就是几个分不清的同名选项，按键也会在它们之间跳。
 * - VID、PID 相同的键盘并成一台；
 * - 只有一个手柄和它们相同时（手柄自带键盘接口），并进这个手柄；
 * - 手柄之间不并：两个同型号的手柄是两台设备。
 * - VID、PID 都是 0（系统没读到）时改按名字分。
 */
fun groupDevices(devices: List<InputDeviceInfo>): List<DeviceGroup> {
    val families = devices.groupBy { d ->
        val name = cleanDeviceName(d.name)
        if (d.vendorId == 0 && d.productId == 0) name else "${d.vendorId}:${d.productId}"
    }
    val out = ArrayList<DeviceGroup>()
    for (family in families.values) {
        val pads = family.filter { it.kind == DeviceKind.GAMEPAD }
        val keyboards = family.filter { it.kind == DeviceKind.KEYBOARD }
        if (pads.size == 1) {
            out += DeviceGroup(named(pads.single(), pads), family.mapTo(LinkedHashSet()) { it.id })
        } else {
            pads.forEach { out += DeviceGroup(named(it, listOf(it)), setOf(it.id)) }
            keyboards.minByOrNull { it.id }?.let { first ->
                val battery = keyboards.firstNotNullOfOrNull { it.batteryPercent }
                out += DeviceGroup(named(first, keyboards).copy(batteryPercent = battery), keyboards.mapTo(LinkedHashSet()) { it.id })
            }
        }
    }
    // 保持系统列出的先后
    val order = devices.withIndex().associate { (i, d) -> d.id to i }
    return out.sortedBy { order.getValue(it.info.id) }
}

/** 各接口的名字常带着后缀（「… System Control」），最短的那个就是设备本来的名字。 */
private fun named(info: InputDeviceInfo, family: List<InputDeviceInfo>): InputDeviceInfo {
    val name = family.map { cleanDeviceName(it.name) }.filter { it.isNotEmpty() }.minByOrNull { it.length }
    return info.copy(name = name.orEmpty())
}

/** 系统把厂商名和产品名拼在一起，两个一样时名字会重复一遍：「Foo Keyboard Foo Keyboard」只留一遍。 */
fun cleanDeviceName(name: String): String {
    val words = name.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
    for (n in words.size / 2 downTo 1) {
        val repeated = (0 until n).all { words[it].equals(words[n + it], ignoreCase = true) }
        if (repeated) return words.drop(n).joinToString(" ")
    }
    return words.joinToString(" ")
}
