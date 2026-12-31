package dev.toolbox.core

/** 低 16 位写成四位大写十六进制，不带 0x：「6985」「000A」。 */
fun hex4(value: Int): String = (value and 0xFFFF).toString(16).uppercase().padStart(4, '0')
