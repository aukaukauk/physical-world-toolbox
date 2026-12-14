package dev.toolbox.feature.textboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 全屏下面的那一页：打字，或常用语列表。 */
enum class BoardPage { TYPE, PHRASES }

/** 全屏展示的配色，几套固定的；具体颜色在页面里取。名字会存下来，不要改。 */
enum class BoardPalette {
    /** 暖白底、深色字。 */
    PAPER,

    /** 淡黄底、深色字。 */
    YELLOW,

    /** 深色底、暖白字。 */
    DARK,

    /** 深色底、淡黄字。 */
    DARK_YELLOW,
}

/**
 * 大字板的界面状态（纯数据，预览里直接构造）。正在打的字在输入框自己的状态里，不在这里。
 *
 * @property showing 正在全屏给对方看 [shown]，盖在 [page] 上面。
 * @property shown 全屏展示的那句话；退出以后留着，淡出的过程中还要画。
 * @property turns 展示时顺时针转了几个 90°（0–3）。退出再展示时不变：对方多半还在原来的位置。
 * @property palette 展示用的配色。
 * @property choosingPalette 展示页上的几套配色点开了，正在选。
 * @property canUndo 刚清空，可以撤销。
 * @property phrases 常用语，最新的在前；还没读出来时为 null。
 * @property editingPhrases 常用语在编辑：每行右边有「删除」。
 */
data class TextBoardUiState(
    val page: BoardPage = BoardPage.TYPE,
    val showing: Boolean = false,
    val shown: String = "",
    val turns: Int = 0,
    val palette: BoardPalette = BoardPalette.PAPER,
    val choosingPalette: Boolean = false,
    val canUndo: Boolean = false,
    val phrases: List<String>? = null,
    val editingPhrases: Boolean = false,
)

/**
 * @param defaultPhrases 第一次用时自带的几句。改过一次常用语以后就不再看它，删光了也不会自己回来。
 */
class TextBoardViewModel(
    private val store: TextBoardStore,
    defaultPhrases: List<String>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(TextBoardUiState())
    val state: StateFlow<TextBoardUiState> = _state.asStateFlow()

    private var cleared: String? = null
    private var undoJob: Job? = null
    private var paletteChosen = false

    init {
        viewModelScope.launch(ioDispatcher) {
            val phrases = store.loadPhrases() ?: defaultPhrases
            val name = store.loadPalette()
            val palette = BoardPalette.entries.firstOrNull { it.name == name }
            // 还没读出来就已经选了一套的话，以刚选的为准
            _state.update { it.copy(phrases = phrases, palette = if (paletteChosen) it.palette else palette ?: it.palette) }
        }
    }

    // ── 展示 ──

    /** 全屏展示 [text]，去掉头尾的空白；全是空白时什么也不做。 */
    fun show(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _state.update { it.copy(showing = true, shown = trimmed, choosingPalette = false) }
    }

    /** 点了一下展示的字：回去打字。配色正点开着的话，这一下只把它收起。 */
    fun exitToTyping() = _state.update {
        if (it.choosingPalette) it.copy(choosingPalette = false) else it.copy(showing = false)
    }

    fun turn() = _state.update { it.copy(turns = (it.turns + 1) % 4) }

    /** 点开几套配色。 */
    fun choosePalette() = _state.update { it.copy(choosingPalette = true) }

    /** 选一套配色并记住，选完收起；点的是现在这套时只收起。 */
    fun setPalette(palette: BoardPalette) {
        paletteChosen = true
        val changed = _state.value.palette != palette
        _state.update { it.copy(palette = palette, choosingPalette = false) }
        if (changed) store.savePalette(palette.name)
    }

    // ── 清空、撤销 ──

    /** 输入框刚清空，[text] 是清空前的字；几秒内可以撤销。 */
    fun onCleared(text: String) {
        if (text.isEmpty()) return
        undoJob?.cancel()
        cleared = text
        _state.update { it.copy(canUndo = true) }
        undoJob = viewModelScope.launch {
            delay(UNDO_MILLIS)
            forgetCleared()
        }
    }

    /** 撤销：返回清空前的字，由页面放回输入框；过了时间为 null。 */
    fun undoClear(): String? {
        undoJob?.cancel()
        return cleared.also { forgetCleared() }
    }

    private fun forgetCleared() {
        cleared = null
        _state.update { it.copy(canUndo = false) }
    }

    // ── 常用语 ──

    fun openPhrases() = _state.update { it.copy(page = BoardPage.PHRASES) }

    fun closePhrases() = _state.update { it.copy(page = BoardPage.TYPE, editingPhrases = false) }

    fun setEditing(on: Boolean) = _state.update { it.copy(editingPhrases = on && !it.phrases.isNullOrEmpty()) }

    /** 存在最前面。已经有了、还没读出来时不动。 */
    fun savePhrase(text: String) {
        val phrase = text.trim()
        val phrases = _state.value.phrases ?: return
        if (phrase.isEmpty() || phrase in phrases) return
        setPhrases(listOf(phrase) + phrases)
    }

    /** 删光以后退出编辑。 */
    fun deletePhrase(phrase: String) {
        val phrases = _state.value.phrases ?: return
        if (phrase in phrases) setPhrases(phrases - phrase)
    }

    private fun setPhrases(phrases: List<String>) {
        _state.update { it.copy(phrases = phrases, editingPhrases = it.editingPhrases && phrases.isNotEmpty()) }
        store.savePhrases(phrases)
    }

    /**
     * 系统返回键：展示中回去打字，常用语回到打字。
     *
     * @return 处理掉了没有；false 时由页面退出工具。
     */
    fun back(): Boolean {
        val s = _state.value
        when {
            s.showing -> _state.update { it.copy(showing = false, choosingPalette = false) }
            s.page == BoardPage.PHRASES -> closePhrases()
            else -> return false
        }
        return true
    }

    companion object {
        /** 清空后多久以内可以撤销。 */
        const val UNDO_MILLIS = 5_000L
    }
}
