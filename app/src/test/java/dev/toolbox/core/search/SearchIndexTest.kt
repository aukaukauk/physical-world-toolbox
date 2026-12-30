package dev.toolbox.core.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchIndexTest {
    private fun entry(id: String, title: String = id, subtitle: String? = null, vararg keywords: String) =
        SearchEntry(id, title, subtitle, keywords.toList())

    @Test
    fun oneLetterMatchesInitialsBeforeVowelsAndKeepsExactKeywordPriority() {
        val index = SearchIndex(listOf(
            entry("vowel", "声"),
            entry("initial", "二"),
            entry("word", "甲", null, "二"),
            entry("inside", "甲", null, "声"),
            entry("prefix", "甲", null, "二声"),
            entry("empty", "", null, " ", "Ｘ"),
        ))
        val hits = index.search("Ｅ")
        assertEquals(listOf("initial", "vowel", "word", "prefix", "inside"), hits.map { it.entry.id })
        assertEquals(listOf(62, 41, 23, 22, 21), hits.map { it.score })
        assertEquals(listOf(0..0), hits[1].titleHighlights)
        assertEquals("empty", index.search("x").single().entry.id)
    }

    @Test
    fun readingsExposePolyphonyWithoutDuplicateTones() {
        val expected = mapOf(
            '长' to listOf("chang", "zhang"), '量' to listOf("liang"), '调' to listOf("diao", "tiao"),
            '度' to listOf("du", "duo"), '重' to listOf("zhong", "chong"), '率' to listOf("lv", "shuai"),
            '行' to listOf("xing", "hang"), '乐' to listOf("le", "yue"), '角' to listOf("jiao", "jue"),
            '女' to listOf("nv"),
        )
        for ((ch, wanted) in expected) {
            val actual = Pinyin.readings(ch)
            assertTrue("$ch $actual", actual.containsAll(wanted))
            assertTrue(actual.all { it.matches(Regex("[a-z]+")) })
            assertEquals(actual.distinct(), actual)
        }
        assertEquals(emptyList<String>(), Pinyin.readings('A'))
        assertEquals(emptyList<String>(), Pinyin.readings('☀'))
    }

    @Test
    fun rankingHonorsFieldsAndStableTies() {
        val data = listOf(
            entry("sub", "甲", "sjj"), entry("kcontains", "乙", null, "xsjjx"),
            entry("kprefix", "丙", null, "sjjx"), entry("kexact", "丁", null, "sjj"),
            entry("mixed", "斯级计"), entry("pcontains", "看声级计"), entry("pprefix", "声级计"),
            entry("contains", "看sjj"), entry("prefix", "sjj级"), entry("exact", "ＳＪＪ"),
        )
        val index = SearchIndex(data)
        assertEquals(
            listOf("exact", "prefix", "contains", "mixed", "pprefix", "pcontains", "kexact", "kprefix", "kcontains", "sub"),
            index.search("sjj").map { it.entry.id },
        )
        val phonetic = SearchIndex(listOf(entry("spelling", "计步"), entry("initials", "节Ｉ器")))
        assertEquals(listOf("initials", "spelling"), phonetic.search("ji").map { it.entry.id })
        val ties = SearchIndex(listOf(entry("1", "SJJ较长"), entry("2", "SJJ甲"), entry("3", "SJJ乙")))
        assertEquals(listOf("2", "3", "1"), ties.search("sjj").map { it.entry.id })
    }

    @Test
    fun soundLevelUnitBeatsIncidentalInitialsButLiteralTitlesStillWin() {
        val input = listOf(
            entry("other", "声级计别名", null, "db"), entry("speed", "速度表"),
            entry("tool:SOUND_LEVEL", "声级计", null, "dB"), entry("literal", "DB"),
        )
        assertEquals(listOf("literal", "tool:SOUND_LEVEL", "speed", "other"), SearchIndex(input).search("Ｄ ｂ").map { it.entry.id })
    }

    @Test
    fun directAndPhoneticHighlightsUseOriginalIndices() {
        val index = SearchIndex(listOf(entry("id", "  声　级 计", "噪声", "分贝")))
        for (query in listOf("声级", "SHENG J", "sj", "engji")) {
            assertEquals(query, listOf(2..2, 4..4), index.search(query).single().titleHighlights)
        }
        assertEquals(listOf(2..2, 4..4, 6..6), index.search("shengjj").single().titleHighlights)
        for (query in listOf("噪声", "分贝", "fenbei")) assertEquals(emptyList<IntRange>(), index.search(query).single().titleHighlights)
        val latin = SearchIndex(listOf(entry("id", "ＡＲ 测量")))
        assertEquals(listOf(0..1), latin.search(" ar ").single().titleHighlights)
    }

    @Test
    fun eachAlternativeCanMatchIndependentlyAndInsideMixedTitles() {
        val index = SearchIndex(listOf(entry("poly", "重行乐"), entry("other", "Wi-Fi 信号"), entry("unit", "绿灯")))
        for (query in listOf("chonghangyue", "zhongxingle", "cxy", "zhonghy", "onghangy")) {
            assertEquals(query, "poly", index.search(query).firstOrNull()?.entry?.id)
        }
        assertEquals("unit", index.search("lvdeng").single().entry.id)
        assertEquals(listOf(0..4, 6..7), index.search("wi-fixh").single().titleHighlights)
        assertTrue(index.search("chongmissing").isEmpty())
    }

    @Test
    fun emptyMissingAndLimitAreHandled() {
        val index = SearchIndex(listOf(entry("甲", "计步"), entry("乙", "计步器")))
        for (query in listOf("", " 　\t", "never-used", "a".repeat(10000))) assertTrue(index.search(query).isEmpty())
        assertTrue(index.search("计", 0).isEmpty())
        assertTrue(index.search("计", -1).isEmpty())
        assertEquals("甲", index.search("计", 1).single().entry.id)
    }

    @Test
    fun longPolyphonicInputDoesNotEnumerateAllPronunciationCombinations() {
        val title = "长行".repeat(80)
        val hit = SearchIndex(listOf(entry("poly", title))).search("zhanghang".repeat(40) + "changxing".repeat(40)).single()
        assertEquals(listOf(title.indices), hit.titleHighlights)
    }
}
