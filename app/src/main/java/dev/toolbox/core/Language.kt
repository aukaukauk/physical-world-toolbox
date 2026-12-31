package dev.toolbox.core

/**
 * 不经过字符串资源的文字用哪种语言：蓝牙编号表、录制的列名、NFC 芯片说明这些写在纯 Kotlin 里的。
 * 界面上的文字都在 `values/`（中文，默认）和 `values-en/`，这里只管代码里的那一小部分。
 *
 * 跟着资源走：值来自两种语言各有一份的布尔资源 `language_english`，进程启动、语言变了、页面重建时由
 * `ToolboxApp` 和 `MainActivity` 写入。单元测试里没有人写，一直是中文。
 */
object AppLanguage {
    @Volatile
    var english: Boolean = false
}

/**
 * 按现在的语言取一份。每次用的时候取：语言会在进程活着时变，结果不要存进 `val`（长期留着的表用 [Term]）。
 */
fun tr(zh: String, en: String): String = if (AppLanguage.english) en else zh

/** 两句话接在一起写时中间隔的：中文句号后面不空，英文空一格。 */
val sentenceGap: String get() = tr("", " ")

/** 查表用的中英名称，用到时再按语言取 [text]。 */
class Term(private val zh: String, private val en: String) {
    val text: String get() = tr(zh, en)
}
