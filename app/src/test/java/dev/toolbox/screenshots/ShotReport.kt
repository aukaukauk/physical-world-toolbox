package dev.toolbox.screenshots

import java.io.File
import java.util.Locale

/**
 * 一次截图运行的记录，写在输出目录里：`report.tsv` 每张一行，`summary.txt` 是到目前为止的统计（每张画完都重写，
 * 中途停掉也看得到画了多少）。建的时候先清空输出目录，目录里只留这一次的图。
 *
 * 截图测试一张一张按顺序跑，这里不考虑并发。
 */
class ShotReport(val dir: File, private val nanoTime: () -> Long = System::nanoTime) {

    enum class Outcome(val label: String) {
        SAVED("成功"),

        /** 也存了图，但预览一直在动画，是让画面停住以后截的，动画中的部分可能停在半路。 */
        FROZEN("成功（动画停住后截的）"),
        SKIPPED("跳过"),
        FAILED("失败"),
    }

    private val started = nanoTime()
    private val outcomes = Outcome.entries.associateWith { 0 }.toMutableMap()
    private val skipReasons = linkedMapOf<String, Int>()
    private val reportFile = File(dir, REPORT_FILE)
    private val summaryFile = File(dir, SUMMARY_FILE)

    init {
        dir.deleteRecursively()
        dir.mkdirs()
        reportFile.writeText(listOf("结果", "截图", "预览名", "毫秒", "原因", "异常").joinToString("\t", postfix = "\n"))
    }

    /** [shot] 是配置加预览全名（`phone:feature.noiserng.…`）；[reason] 只给跳过的；[error] 是跳过或失败时的异常。 */
    fun record(shot: String, previewName: String, outcome: Outcome, millis: Long, reason: String? = null, error: Throwable? = null) {
        outcomes[outcome] = outcomes.getValue(outcome) + 1
        if (outcome == Outcome.SKIPPED) skipReasons[reason.orEmpty()] = (skipReasons[reason.orEmpty()] ?: 0) + 1
        val row = listOf(outcome.label, shot, previewName, millis.toString(), reason.orEmpty(), error?.let(::describe).orEmpty())
        reportFile.appendText(row.joinToString("\t", postfix = "\n") { it.replace(Regex("[\t\r\n]+"), " ") })
        summaryFile.writeText(summary())
    }

    fun summary(): String = buildString {
        val total = outcomes.values.sum()
        val seconds = (nanoTime() - started) / 1_000_000_000
        val frozen = outcomes.getValue(Outcome.FROZEN)
        append(String.format(Locale.ROOT, "截图 %d 张：成功 %d", total, outcomes.getValue(Outcome.SAVED) + frozen))
        if (frozen > 0) append(String.format(Locale.ROOT, "（其中 %d 张一直有动画，是停住画面以后截的）", frozen))
        append(
            String.format(
                Locale.ROOT,
                "，跳过 %d，失败 %d。从第一张开始用时 %d 分 %d 秒。\n",
                outcomes.getValue(Outcome.SKIPPED), outcomes.getValue(Outcome.FAILED), seconds / 60, seconds % 60,
            ),
        )
        if (skipReasons.isNotEmpty()) {
            append("跳过的原因：\n")
            skipReasons.entries.sortedByDescending { it.value }.forEach { (reason, count) -> append("  $reason：$count\n") }
        }
        if (outcomes.getValue(Outcome.FAILED) > 0) append("失败的预览和异常见 $REPORT_FILE。\n")
    }

    companion object {
        const val REPORT_FILE = "report.tsv"
        const val SUMMARY_FILE = "summary.txt"

        /** 一行说清异常：最里面那层的类型和消息，加上应用代码里最近的一帧。 */
        fun describe(error: Throwable): String {
            val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(10).toList()
            val root = chain.last()
            val message = root.message?.lineSequence()?.firstOrNull()?.take(200)
            val head = root.javaClass.name + (message?.let { ": $it" } ?: "")
            val frame = chain.asSequence().flatMap { it.stackTrace.asSequence() }
                .firstOrNull { it.className.startsWith("dev.toolbox.") && !it.className.startsWith("dev.toolbox.screenshots.") }
            return head + (frame?.let { " @ ${it.fileName}:${it.lineNumber}" } ?: "")
        }
    }
}
