package dev.toolbox.core.search

/** 可搜索的条目。id 由调用方用来打开对应工具或数据源。 */
data class SearchEntry(val id: String, val title: String, val subtitle: String?, val keywords: List<String>)

/** 高亮范围为原始标题的 UTF-16 字符下标，闭区间；命中说明或别名时为空。 */
data class SearchHit(val entry: SearchEntry, val score: Int, val titleHighlights: List<IntRange>)

private fun fold(ch: Char): Char = when {
    ch in '！'..'～' -> (ch.code - 0xfee0).toChar().lowercaseChar()
    else -> ch.lowercaseChar()
}

private fun normalize(value: String): String = buildString(value.length) {
    for (ch in value) if (!ch.isWhitespace()) append(fold(ch))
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

/** 每字保存独立读音；不枚举相邻多音字的组合。英文与标点在拼音序列里保持字面值。 */
private class IndexedText(value: String) {
    val text = normalize(value)
    private val rawOffsets = value.indices.filter { !value[it].isWhitespace() }.toIntArray()
    private val readings = text.map(Pinyin::readings)
    private val hasPinyin = readings.any { it.isNotEmpty() }
    private val spellings = if (!hasPinyin) emptyList() else readings.mapIndexed { index, alternatives ->
        alternatives.ifEmpty { listOf(text[index].toString()) }
    }
    private val maxLength = spellings.sumOf { forms -> forms.maxOf { it.length } }

    fun literal(query: String): Match? {
        val start = text.indexOf(query)
        return if (start < 0) null else match(start, start + query.lastIndex, text.length)
    }

    fun highlights(hit: Match): List<IntRange> = buildList {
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
        if (!hasPinyin || query.length > text.length) return null
        for (start in 0..text.length - query.length) {
            if (query.indices.all { q -> spellings[start + q].any { it[0] == query[q] } }) {
                return match(start, start + query.lastIndex, text.length)
            }
        }
        return null
    }

    /**
     * 从后往前逐字匹配，两个工作行只与查询长度有关。行中存结束字下标加一的二倍，
     * 最低位表示查询恰好到达音节末尾。保留最远的可行终点，便于识别完整别名。
     */
    fun spelled(query: String): Match? {
        if (!hasPinyin || query.length > maxLength) return null
        var next = IntArray(query.length)
        var current = IntArray(query.length)
        var best: Match? = null
        for (index in spellings.indices.reversed()) {
            val forms = spellings[index]
            for (q in query.indices) {
                var end = 0
                for (form in forms) {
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
                for (form in forms) {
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

    fun find(query: String, phonetic: Boolean): SearchHit? {
        title.literal(query)?.let { return SearchHit(entry, 80 + it.rank, title.highlights(it)) }
        if (entry.matchesSoundLevelUnit(query)) return SearchHit(entry, 70, emptyList())
        if (phonetic) {
            title.initials(query)?.let { return SearchHit(entry, 60 + it.rank.coerceAtMost(PREFIX), title.highlights(it)) }
            title.spelled(query)?.let { return SearchHit(entry, 40 + it.rank.coerceAtMost(PREFIX), title.highlights(it)) }
        }
        var keywordRank = 0
        for (word in keywords) {
            keywordRank = maxOf(keywordRank, word.literal(query)?.rank ?: 0)
            if (keywordRank == EXACT) break
            if (phonetic) {
                keywordRank = maxOf(keywordRank, word.initials(query)?.rank ?: 0, word.spelled(query)?.rank ?: 0)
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
        val term = normalize(query)
        if (term.isEmpty() || limit <= 0) return emptyList()
        val phonetic = term.all { it.code < 128 }
        return index.mapNotNull { it.find(term, phonetic) }
            .sortedWith(compareByDescending<SearchHit> { it.score }.thenBy { it.entry.title.length })
            .take(limit)
    }
}
