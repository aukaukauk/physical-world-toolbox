package dev.toolbox.core.search

/** 可搜索的条目。id 由调用方用来打开对应工具或数据源。 */
data class SearchEntry(val id: String, val title: String, val subtitle: String?, val keywords: List<String>)

/** 高亮范围为原始标题的 UTF-16 字符下标，闭区间；命中说明或别名时为空。 */
data class SearchHit(val entry: SearchEntry, val score: Int, val titleHighlights: List<IntRange>)

private fun fold(ch: Char): Char = when {
    ch in '！'..'～' -> (ch.code - 0xfee0).toChar().lowercaseChar()
    else -> ch.lowercaseChar()
}

private fun normalize(value: String): String {
    val first = value.indexOfFirst { it.isWhitespace() || it != fold(it) }
    if (first < 0) return value
    return buildString(value.length) {
        append(value, 0, first)
        for (i in first until value.length) if (!value[i].isWhitespace()) append(fold(value[i]))
    }
}

private const val CONTAINS = 1
private const val PREFIX = 2
private const val EXACT = 3

private data class Match(val start: Int, val end: Int, val rank: Int)

private fun match(start: Int, end: Int, length: Int, wholeStart: Boolean = start == 0, wholeEnd: Boolean = true) =
    Match(start, end, when {
        !wholeStart -> CONTAINS
        wholeEnd && end == length - 1 -> EXACT
        else -> PREFIX
    })

// 字母和数字各占一位，其他字符共享高 28 位，冲突时仍按原文逐字匹配。
private fun String.letters(): Long {
    var mask = 0L
    for (ch in this) {
        val bit = when (ch) {
            in 'a'..'z' -> ch - 'a'
            in '0'..'9' -> 26 + (ch - '0')
            else -> 36 + ch.code % 28
        }
        mask = mask or (1L shl bit)
    }
    return mask
}

/** 工作行属于一次查询。不同线程同时搜同一份目录时不共享，拼写根本不可能匹配时也不用申请。 */
private class Query(val text: String) {
    val letters = text.letters()
    val phonetic = text.all { it.code < 128 }
    val singleLetter = text.length == 1 && text[0] in 'a'..'z'
    private var rows: Array<IntArray>? = null

    fun work(): Array<IntArray> {
        val previous = rows ?: return Array(2) { IntArray(text.length) }.also { rows = it }
        // 第二行的每个位置都会先写后读。
        previous[0].fill(0)
        return previous
    }
}

/** 每字保存独立读音；不枚举相邻多音字的组合。英文与标点在拼音序列里保持字面值。 */
private class IndexedText(value: String) {
    val text = normalize(value)
    private val rawOffsets = if (text.length == value.length) null else IntArray(text.length).also { offsets ->
        var pos = 0
        for (i in value.indices) if (!value[i].isWhitespace()) offsets[pos++] = i
    }
    private val literalLetters = text.letters()
    private val spellings: List<List<String>>
    private val phoneticLetters: Long
    private val maxLength: Int

    init {
        val readings = text.mapTo(ArrayList(text.length), Pinyin::readings)
        spellings = if (readings.none { it.isNotEmpty() }) emptyList() else {
            for (index in readings.indices) {
                if (readings[index].isEmpty()) readings[index] = listOf(text[index].toString())
            }
            readings
        }
        var mask = 0L
        var length = 0
        for (forms in spellings) {
            var longest = 0
            for (i in forms.indices) {
                val form = forms[i]
                longest = maxOf(longest, form.length)
                mask = mask or form.letters()
            }
            length += longest
        }
        phoneticLetters = mask
        maxLength = length
    }

    fun canSpell(term: Query): Boolean =
        term.phonetic && term.text.length <= maxLength && (term.letters and phoneticLetters) == term.letters

    /** 单个拉丁字母只可能完整匹配、命中开头、或在内部出现。位图已精确记录字母，无需跑动态规划。 */
    fun letterRank(term: Query): Int {
        if (letters and term.letters == 0L) return 0
        val ch = term.text[0]
        val first = spellings.firstOrNull()
        val prefix = text[0] == ch || first != null && first.indices.any { first[it][0] == ch }
        return if (!prefix) CONTAINS else if (text.length == 1) EXACT else PREFIX
    }

    fun literal(term: Query): Match? {
        if ((term.letters and literalLetters) != term.letters) return null
        val query = term.text
        val start = text.indexOf(query)
        return if (start < 0) null else match(start, start + query.lastIndex, text.length)
    }

    val letters: Long get() = literalLetters or phoneticLetters

    fun highlights(hit: Match): List<IntRange> = if (rawOffsets == null) listOf(hit.start..hit.end) else buildList {
        var first = rawOffsets[hit.start]
        var last = first
        for (index in hit.start + 1..hit.end) {
            val pos = rawOffsets[index]
            if (pos > last + 1) {
                add(first..last)
                first = pos
            }
            last = pos
        }
        add(first..last)
    }

    fun initials(query: String): Match? {
        startLoop@ for (start in 0..text.length - query.length) {
            for (q in query.indices) {
                val forms = spellings[start + q]
                if (forms.indices.none { forms[it][0] == query[q] }) continue@startLoop
            }
            return match(start, start + query.lastIndex, text.length)
        }
        return null
    }

    /**
     * 从后往前逐字匹配，两个工作行只与查询长度有关。行中存结束字下标加一的二倍，
     * 最低位表示查询恰好到达音节末尾。保留最远的可行终点，便于识别完整别名。
     */
    fun spelled(term: Query): Match? {
        val query = term.text
        if (term.singleLetter) {
            // 此处只查标题，首字母已经试过，剩下的匹配必定在音节内。
            for (index in spellings.indices) {
                val forms = spellings[index]
                if (forms.indices.any { query[0] in forms[it] }) return Match(index, index, CONTAINS)
            }
            return null
        }
        val work = term.work()
        var next = work[0]
        var current = work[1]
        var best: Match? = null
        for (index in spellings.indices.reversed()) {
            val forms = spellings[index]
            for (q in query.indices) {
                var end = 0
                for (i in forms.indices) {
                    val form = forms[i]
                    if (query[q] != form[0]) continue
                    end = maxOf(end, advance(query, q, form, 0, index, next))
                    // 同一个字也可只输入首字母，下一字从完整的音节边界开始。
                    val initialEnd = if (q == query.lastIndex) 2 * (index + 1) + 1 else next[q + 1]
                    end = maxOf(end, initialEnd)
                }
                current[q] = end
            }
            var end = current[0]
            val boundary = end > 0
            if (!boundary) {
                // 全拼包含也可以从音节中间开始，例如 engji 匹配「声级」。
                for (i in forms.indices) {
                    val form = forms[i]
                    for (offset in 1 until form.length) {
                        if (form[offset] == query[0]) end = maxOf(end, advance(query, 0, form, offset, index, next))
                    }
                }
            }
            if (end > 0) best = match(index, end / 2 - 1, text.length, index == 0 && boundary, end % 2 != 0)
            val swap = next
            next = current
            current = swap
        }
        return best
    }

    private fun advance(query: String, q: Int, form: String, offset: Int, index: Int, next: IntArray): Int {
        val available = form.length - offset
        val remaining = query.length - q
        if (!query.regionMatches(q, form, offset, minOf(remaining, available))) return 0
        if (remaining > available) return next[q + available]
        return 2 * (index + 1) + if (remaining == available) 1 else 0
    }
}

private class IndexedEntry(val entry: SearchEntry) {
    val title = IndexedText(entry.title)
    val keywords = entry.keywords.map(::IndexedText)
    val subtitle = entry.subtitle?.let(::normalize)
    // 整条记录都没有的字，标题、拼音、各个别名和说明不必再各查一次。
    private val letters = keywords.fold(title.letters or (subtitle?.letters() ?: 0L)) { mask, word -> mask or word.letters }

    fun find(term: Query): SearchHit? {
        if (term.letters and letters != term.letters) return null
        val query = term.text
        title.literal(term)?.let { return SearchHit(entry, 80 + it.rank, title.highlights(it)) }
        if (entry.matchesSoundLevelUnit(query)) return SearchHit(entry, 70, emptyList())
        if (title.canSpell(term)) {
            title.initials(query)?.let { return SearchHit(entry, 60 + it.rank.coerceAtMost(PREFIX), title.highlights(it)) }
            title.spelled(term)?.let { return SearchHit(entry, 40 + it.rank.coerceAtMost(PREFIX), title.highlights(it)) }
        }
        var keywordRank = 0
        for (i in keywords.indices) {
            val word = keywords[i]
            if (term.singleLetter) {
                keywordRank = maxOf(keywordRank, word.letterRank(term))
                if (keywordRank == EXACT) break
                continue
            }
            keywordRank = maxOf(keywordRank, word.literal(term)?.rank ?: 0)
            if (keywordRank == EXACT) break
            if (word.canSpell(term)) {
                keywordRank = maxOf(keywordRank, word.initials(query)?.rank ?: 0)
                if (keywordRank == EXACT) break
                keywordRank = maxOf(keywordRank, word.spelled(term)?.rank ?: 0)
                if (keywordRank == EXACT) break
            }
        }
        if (keywordRank > 0) return SearchHit(entry, 20 + keywordRank, emptyList())
        if (subtitle?.contains(query) == true) return SearchHit(entry, 1, emptyList())
        return null
    }
}

/** 目录或语言变化时重建索引；同一个实例可以供多次和并发查询复用。 */
class SearchIndex(entries: List<SearchEntry>) {
    private val index = entries.map(::IndexedEntry)

    /** 同分时标题短的优先，再按输入顺序。空查询和非正上限返回空列表。 */
    fun search(query: String, limit: Int = 20): List<SearchHit> {
        if (limit <= 0) return emptyList()
        val term = normalize(query)
        if (term.isEmpty()) return emptyList()
        val search = Query(term)
        val hits = ArrayList<SearchHit>()
        for (i in index.indices) index[i].find(search)?.let(hits::add)
        hits.sortWith(order)
        return if (hits.size <= limit) hits else hits.take(limit)
    }

    private companion object {
        val order = Comparator<SearchHit> { a, b ->
            val score = b.score.compareTo(a.score)
            if (score != 0) score else a.entry.title.length.compareTo(b.entry.title.length)
        }
    }
}
