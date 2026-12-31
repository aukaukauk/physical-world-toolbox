package dev.toolbox.feature.noiserng

import dev.toolbox.core.AppLanguage

/**
 * 把结果拼成 16 × 16 的格子：三位以内的整数和硬币的「正」「反」（英文是 H、T）。纯函数，格子的行列和密钥那 256 格一样。
 *
 * 数字有两套：横竖都占两格的大字，和一格粗的小字。大字放不下才用小字。
 */
internal object ResultDots {
    const val SIDE = 16

    /** 每一格亮不亮，一行一行排；放不下为 null。 */
    fun of(request: DrawRequest, values: List<Long>): BooleanArray? = when (request) {
        DrawRequest.Coin -> layout(listOf(coin(values.single() == 1L)), 0)
        is DrawRequest.Integer -> values.singleOrNull()?.let { number(it) }
        else -> null
    }

    private fun coin(heads: Boolean) = when {
        AppLanguage.english -> if (heads) HEADS_EN else TAILS_EN
        else -> if (heads) HEADS else TAILS
    }

    private fun number(v: Long): BooleanArray? {
        val text = v.toString()
        // 十亿也才十来个字符，先挡掉，免得白排一遍
        if (text.length > MAX_CHARS) return null
        return layout(text.map { if (it == '-') BIG_MINUS else BIG[it - '0'] }, 2)
            ?: layout(text.map { if (it == '-') SMALL_MINUS else SMALL[it - '0'] }, 1)
    }

    /** 从左到右排开，隔 [gap] 列，整体居中。 */
    private fun layout(glyphs: List<List<String>>, gap: Int): BooleanArray? {
        val width = glyphs.sumOf { it[0].length } + gap * (glyphs.size - 1)
        if (width > SIDE) return null
        val out = BooleanArray(SIDE * SIDE)
        var x = (SIDE - width) / 2
        for (glyph in glyphs) {
            val y = (SIDE - glyph.size) / 2
            glyph.forEachIndexed { r, line ->
                line.forEachIndexed { c, ch -> if (ch == '#') out[(y + r) * SIDE + x + c] = true }
            }
            x += glyph[0].length + gap
        }
        return out
    }

    private const val MAX_CHARS = 4

    private fun glyph(rows: String) = rows.trimIndent().lines()

    /** 6 × 12。 */
    private val BIG = listOf(
        glyph(".####.\n######\n##..##\n##..##\n##..##\n##..##\n##..##\n##..##\n##..##\n##..##\n######\n.####."),
        glyph("..##..\n.###..\n####..\n####..\n..##..\n..##..\n..##..\n..##..\n..##..\n..##..\n######\n######"),
        glyph(".####.\n######\n##..##\n....##\n....##\n...###\n..###.\n.###..\n###...\n##....\n######\n######"),
        glyph(".####.\n######\n##..##\n....##\n....##\n..###.\n..###.\n....##\n....##\n##..##\n######\n.####."),
        glyph("##..##\n##..##\n##..##\n##..##\n##..##\n######\n######\n....##\n....##\n....##\n....##\n....##"),
        glyph("######\n######\n##....\n##....\n#####.\n######\n....##\n....##\n....##\n##..##\n######\n.####."),
        glyph(".####.\n######\n##..##\n##....\n##....\n#####.\n######\n##..##\n##..##\n##..##\n######\n.####."),
        glyph("######\n######\n....##\n....##\n...##.\n...##.\n..##..\n..##..\n..##..\n..##..\n..##..\n..##.."),
        glyph(".####.\n######\n##..##\n##..##\n##..##\n.####.\n.####.\n##..##\n##..##\n##..##\n######\n.####."),
        glyph(".####.\n######\n##..##\n##..##\n##..##\n######\n.#####\n....##\n....##\n##..##\n######\n.####."),
    )
    private val BIG_MINUS = glyph("####\n####")

    /** 4 × 10，「1」窄一列。 */
    private val SMALL = listOf(
        glyph(".##.\n#..#\n#..#\n#..#\n#..#\n#..#\n#..#\n#..#\n#..#\n.##."),
        glyph(".#.\n##.\n.#.\n.#.\n.#.\n.#.\n.#.\n.#.\n.#.\n###"),
        glyph(".##.\n#..#\n...#\n...#\n...#\n..#.\n.#..\n#...\n#...\n####"),
        glyph(".##.\n#..#\n...#\n...#\n.##.\n...#\n...#\n...#\n#..#\n.##."),
        glyph("#..#\n#..#\n#..#\n#..#\n#..#\n####\n...#\n...#\n...#\n...#"),
        glyph("####\n#...\n#...\n#...\n###.\n...#\n...#\n...#\n#..#\n.##."),
        glyph(".##.\n#..#\n#...\n#...\n###.\n#..#\n#..#\n#..#\n#..#\n.##."),
        glyph("####\n...#\n...#\n...#\n..#.\n..#.\n.#..\n.#..\n.#..\n.#.."),
        glyph(".##.\n#..#\n#..#\n#..#\n.##.\n#..#\n#..#\n#..#\n#..#\n.##."),
        glyph(".##.\n#..#\n#..#\n#..#\n#..#\n.###\n...#\n...#\n#..#\n.##."),
    )
    private val SMALL_MINUS = glyph("###\n...")

    /** 14 × 14。 */
    private val HEADS = glyph(
        """
        ##############
        ##############
        ......##......
        ......##......
        ......##......
        ..##..##......
        ..##..######..
        ..##..######..
        ..##..##......
        ..##..##......
        ..##..##......
        ..##..##......
        ##############
        ##############
        """,
    )
    private val TAILS = glyph(
        """
        ..############
        ..############
        ..##..........
        ..##..........
        ..###########.
        ..###########.
        ..##.##....##.
        ..##.###..###.
        ..##..######..
        ..##...####...
        .##...######..
        .##.####..###.
        ##..###....###
        ##..#.......##
        """,
    )

    /** 英文的 H 和 T，10 × 14。 */
    private val HEADS_EN = glyph(
        """
        ##......##
        ##......##
        ##......##
        ##......##
        ##......##
        ##......##
        ##########
        ##########
        ##......##
        ##......##
        ##......##
        ##......##
        ##......##
        ##......##
        """,
    )
    private val TAILS_EN = glyph(
        """
        ##########
        ##########
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        ....##....
        """,
    )
}

/** 拼不成格子的结果（几个数、大数、密码、密钥）写成字时的分行。 */
internal object ResultLines {
    /** 从一行放得最多，到一行只放一个；密码是一整串，平均切成几段。每个元素是一种排法，行间是换行符。 */
    fun candidates(request: DrawRequest, values: List<Long>): List<String> = when (request) {
        is DrawRequest.Password -> {
            val text = NoiseFormat.password(request.charset, values)
            (1..PASSWORD_LINES).map { n -> text.chunked((text.length + n - 1) / n).joinToString("\n") }
        }
        is DrawRequest.Hex -> pack(NoiseFormat.hexGroups(values).split(" "), " ")
        is DrawRequest.Integer -> pack(values.map { NoiseFormat.signed(it) }, "  ")
        DrawRequest.Coin -> emptyList()
    }.distinct()

    private fun pack(parts: List<String>, gap: String): List<String> =
        (parts.size downTo 1).map { perLine -> parts.chunked(perLine).joinToString("\n") { it.joinToString(gap) } }

    /**
     * 挑一种排法：行数最少、字又不小于 [readable] 的；都达不到就挑字最大的。
     *
     * @param sizes 各种排法最大能用多大的字，按行数从少到多。
     */
    fun pick(sizes: List<Int>, readable: Int): Int =
        sizes.indexOfFirst { it >= readable }.takeIf { it >= 0 } ?: sizes.indices.maxBy { sizes[it] }

    private const val PASSWORD_LINES = 3
}
