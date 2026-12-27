package dev.toolbox.feature.hid

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.feature.irlibrary.ImportDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/** 列表里的一份脚本，已经拆成行。 */
data class HidScript(val name: String, val text: String, val lines: List<DuckyLine>)

/**
 * 正在写的一份。[original] 是它现在存着的名称，还没存过为 null。
 *
 * @property id 每次打开编辑都换一个：输入框自己拿着文字，靠它知道换了一份，要重新填。
 */
data class ScriptDraft(val original: String?, val name: String, val text: String, val id: Int = 0)

/** 读数区下面要说的一句：导入、导出、存盘没成的原因。 */
enum class ScriptNotice { NOT_TEXT, TOO_BIG, UNREADABLE, NO_PICKER, NOT_SAVED, NOT_EXPORTED }

/**
 * @property loaded 读过盘了；之前列表空着不算「没有脚本」。
 * @property selected 选中的那一份的名称。
 * @property editing 正在写的一份；不在写时为 null。
 */
data class ScriptsUiState(
    val loaded: Boolean = false,
    val scripts: List<HidScript> = emptyList(),
    val selected: String? = null,
    val editing: ScriptDraft? = null,
    val notice: ScriptNotice? = null,
) {
    val current: HidScript? get() = scripts.firstOrNull { it.name == selected }
}

/**
 * 脚本的列表、选中、编辑、导入导出。跑脚本在 [HidViewModel]。
 * 读写盘和拆行都在 [io] 上，一次一件；所有公开方法在主线程上调。
 *
 * 编辑没有「放弃」：离开编辑页、退到后台都会存，和别处的编辑一样。
 *
 * @param untitled 没起名字时用的名称。
 */
class ScriptsViewModel(
    private val store: ScriptStore,
    private val untitled: String,
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1, "hid-scripts"),
) : ViewModel() {
    private val mutableState = MutableStateFlow(ScriptsUiState())
    val state: StateFlow<ScriptsUiState> = mutableState.asStateFlow()

    private var drafts = 0

    init {
        viewModelScope.launch {
            val scripts = withContext(io) { attempt { store.load() }.orEmpty().map(::script) }
            mutableState.update { it.copy(loaded = true, scripts = scripts, selected = scripts.firstOrNull()?.name) }
        }
    }

    fun select(name: String) = mutableState.update { it.copy(selected = name, notice = null) }

    /** 写一份新的。 */
    fun startNew() = open(ScriptDraft(null, "", "", ++drafts))

    /** 改选中的那一份；一份都没有时写新的。 */
    fun editCurrent() {
        val s = state.value
        if (!s.loaded) return
        val current = s.current ?: return startNew()
        open(ScriptDraft(current.name, current.name, current.text, ++drafts))
    }

    private fun open(draft: ScriptDraft) = mutableState.update { it.copy(editing = draft, notice = null) }

    fun setDraftName(name: String) = mutableState.update { it.copy(editing = it.editing?.copy(name = name)) }

    fun setDraftText(text: String) = mutableState.update { it.copy(editing = it.editing?.copy(text = text)) }

    /** 存下正在写的，不离开编辑（退到后台时）。 */
    fun saveDraft() {
        val saved = commitDraft() ?: return
        mutableState.update { it.copy(editing = it.editing?.copy(original = saved)) }
    }

    /** 写完了：存下、选中它、回到列表。 */
    fun finishEditing() {
        commitDraft()
        mutableState.update { it.copy(editing = null) }
    }

    /** 删掉正在写的这一份，回到列表。 */
    fun deleteDraft() {
        val name = state.value.editing?.original
        mutableState.update { s ->
            val at = s.scripts.indexOfFirst { it.name == name }
            val left = s.scripts.filter { it.name != name }
            val next = if (s.selected == name) left.getOrNull(at.coerceIn(0, maxOf(left.lastIndex, 0)))?.name else s.selected
            s.copy(scripts = left, selected = next, editing = null)
        }
        if (name != null) persist { store.delete(name) }
    }

    /** 把正在写的放进列表并存盘，返回存下的名称；没有要存的为 null。 */
    private fun commitDraft(): String? {
        val s = state.value
        val draft = s.editing ?: return null
        // 新开的一份什么都没写，就当没开过
        if (draft.original == null && draft.text.isBlank()) return null
        val wanted = cleanScriptName(draft.name).ifEmpty { draft.original ?: untitled }
        val name = freeScriptName(wanted, s.scripts.map { it.name }.filter { it != draft.original })
        val old = s.scripts.firstOrNull { it.name == draft.original }
        if (old != null && old.name == name && old.text == draft.text) return name
        put(script(StoredScript(name, draft.text)), draft.original)
        return name
    }

    private fun put(script: HidScript, replacing: String?) {
        mutableState.update { s ->
            val at = s.scripts.indexOfFirst { it.name == replacing }
            val scripts = if (at >= 0) s.scripts.toMutableList().also { it[at] = script } else listOf(script) + s.scripts
            s.copy(scripts = scripts, selected = script.name)
        }
        persist { store.write(StoredScript(script.name, script.text), replacing) }
    }

    private fun persist(work: () -> Unit) {
        viewModelScope.launch {
            // 写完马上退出页面，也要写到底
            if (withContext(io + NonCancellable) { attempt { work() } } == null) notify(ScriptNotice.NOT_SAVED)
        }
    }

    // ── 导入、导出 ──

    fun import(document: ImportDocument) {
        mutableState.update { it.copy(notice = null) }
        viewModelScope.launch {
            var trouble = ScriptNotice.UNREADABLE
            val read = withContext(io) {
                attempt {
                    val bytes = document.readBytes(MAX_SCRIPT_BYTES)
                    val text = bytes?.let(::decodeScript)
                    if (text == null) trouble = if (bytes == null) ScriptNotice.TOO_BIG else ScriptNotice.NOT_TEXT
                    text?.let { script(StoredScript(document.displayName().orEmpty(), it)) }
                }
            }
            if (read == null) return@launch notify(trouble)
            val base = cleanScriptName(read.name.removeSuffix(".txt").removeSuffix(".TXT")).ifEmpty { untitled }
            put(read.copy(name = freeScriptName(base, state.value.scripts.map { it.name })), replacing = null)
        }
    }

    fun onPickerMissing() = notify(ScriptNotice.NO_PICKER)

    /** 把正在写的这一份写到用户选的地方，[open] 打开要写的文件。 */
    fun export(open: () -> OutputStream?) {
        val text = state.value.editing?.text ?: return notify(ScriptNotice.NOT_EXPORTED)
        viewModelScope.launch {
            val done = withContext(io) {
                attempt { open()?.use { it.write(text.toByteArray(Charsets.UTF_8)) } }
            }
            if (done == null) notify(ScriptNotice.NOT_EXPORTED)
        }
    }

    private fun notify(notice: ScriptNotice) = mutableState.update { it.copy(notice = notice) }

    private fun script(stored: StoredScript) = HidScript(stored.name, stored.text, parseDucky(stored.text))

    /** 读写文件；读不了、写不了、没有权限时为 null。 */
    private inline fun <T> attempt(work: () -> T): T? = try {
        work()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
