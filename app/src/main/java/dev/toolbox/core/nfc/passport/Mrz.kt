package dev.toolbox.core.nfc.passport

import java.time.DateTimeException
import java.time.LocalDate

/**
 * 机读码的校验位：各字符值（`0–9` → 0–9，`A–Z` → 10–35，`<` 和其余 → 0）依次乘权重 7、3、1 循环，求和 mod 10。
 */
fun mrzCheckDigit(text: String): Int {
    var sum = 0
    text.forEachIndexed { index, c ->
        val value = when (c) {
            in '0'..'9' -> c - '0'
            in 'A'..'Z' -> c - 'A' + 10
            else -> 0
        }
        sum += value * WEIGHTS[index % 3]
    }
    return sum % 10
}

private val WEIGHTS = intArrayOf(7, 3, 1)

/**
 * 算 BAC 钥匙用的那串字符：号码（不足 9 位右补 `<`）+ 校验位 + 生日 + 校验位 + 有效期 + 校验位。
 * 日期都是 YYMMDD。号码超过 9 位时只取前 9 位（长号码的其余部分在机读码的可选数据里，BAC 不用）。
 */
fun bacKeyInput(number: String, birthYYMMDD: String, expiryYYMMDD: String): String {
    val doc = number.take(9).padEnd(9, '<')
    return doc + mrzCheckDigit(doc) + birthYYMMDD + mrzCheckDigit(birthYYMMDD) + expiryYYMMDD + mrzCheckDigit(expiryYYMMDD)
}

/**
 * 护照（两行各 44 个字符）机读码拆出来的字段。三字母代码、号码去掉了末尾的 `<`。
 * 日期写成 `<` 或不存在时为 null。
 */
data class MrzFields(
    val documentCode: String,
    val issuer: String,
    val surname: String,
    val givenNames: String,
    val number: String,
    val nationality: String,
    val birth: LocalDate?,
    val sex: Char,
    val expiry: LocalDate?,
)

/**
 * 拆护照的两行机读码（88 个字符）；其余长度返回 null（卡式证件只显示原文）。
 * 年份：有效期一律 20YY；生日 YY 大于 [today] 的后两位时是 19YY，否则 20YY。
 */
fun parseTd3(text: String, today: LocalDate): MrzFields? {
    if (text.length != 88) return null
    val line1 = text.substring(0, 44)
    val line2 = text.substring(44)
    val nameField = line1.substring(5, 44)
    val split = nameField.indexOf("<<")
    val surname = if (split >= 0) nameField.substring(0, split) else nameField
    val given = if (split >= 0) nameField.substring(split + 2) else ""
    val century = today.year % 100
    return MrzFields(
        documentCode = line1.substring(0, 2).trimFiller(),
        issuer = line1.substring(2, 5).trimFiller(),
        surname = surname.mrzWords(),
        givenNames = given.mrzWords(),
        number = line2.substring(0, 9).trimFiller(),
        nationality = line2.substring(10, 13).trimFiller(),
        birth = mrzDate(line2.substring(13, 19)) { yy -> if (yy > century) 1900 + yy else 2000 + yy },
        sex = line2[20],
        expiry = mrzDate(line2.substring(21, 27)) { yy -> 2000 + yy },
    )
}

/** 机读码按行切开：88 → 两行 44，90 → 三行 30，72 → 两行 36；别的长度原样一行。 */
fun mrzLines(text: String): List<String> = when (text.length) {
    88 -> text.chunked(44)
    90 -> text.chunked(30)
    72 -> text.chunked(36)
    else -> listOf(text)
}

private fun String.trimFiller(): String = trimEnd('<')

/** 姓名段：去掉末尾填充，单个 `<` 换成空格。 */
private fun String.mrzWords(): String = trimEnd('<').replace('<', ' ').trim()

private inline fun mrzDate(yymmdd: String, year: (Int) -> Int): LocalDate? {
    if (yymmdd.length != 6 || yymmdd.any { it !in '0'..'9' }) return null
    val yy = yymmdd.substring(0, 2).toInt()
    val mm = yymmdd.substring(2, 4).toInt()
    val dd = yymmdd.substring(4, 6).toInt()
    return try {
        LocalDate.of(year(yy), mm, dd)
    } catch (_: DateTimeException) {
        null
    }
}
