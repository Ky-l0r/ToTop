package com.totop.app.ui.reviewmaterial

/**
 * 复习资料的本地质量清理结果。
 *
 * @param material 已去掉草稿文字与不合格例题的资料
 * @param skippedExamples 被跳过的例题数（结构不全、含草稿/自我推翻、或超过 8 道）
 * @param droppedLines 被删掉的草稿式正文行
 */
data class ReviewQualityCleanup(
    val material: ReviewMaterial,
    val skippedExamples: Int,
    val droppedLines: Int,
)

/**
 * 复习资料的本地质量闸门。
 *
 * 这一层只做确定性检查，不替代独立求解校验：
 * - 例题必须有题干、答案、详解三项；
 * - 例题最多 8 道，超出部分跳过；
 * - 正文与例题中不得保留明显的草稿/自我推翻句子。
 *
 * 语义层面的“条件是否足够、答案能否推出”由 ReviewMaterialGateway 的模型复核负责。
 */
object ReviewMaterialQuality {
    /** 全篇例题上限。 */
    const val MAX_EXAMPLES: Int = 8

    private val DRAFT_MARKERS: List<String> =
        listOf(
            "前面算错了",
            "刚才算错了",
            "上面算错了",
            "此前算错",
            "重新计算",
            "重新算一遍",
            "换一种方法试试",
            "换个方法试试",
            "这个方法行不通",
            "此路不通",
            "上述结论不成立",
            "前面的结论不成立",
            "我推翻",
            "草稿",
            "待定",
            "暂时不确定",
        )

    private val SELF_NEGATION: List<Regex> =
        listOf(
            Regex("先.{0,12}再推翻"),
            Regex("似乎.{0,16}又不对"),
            Regex("这里.{0,12}可能有问题"),
        )

    /** 清理一份资料；不会改动掌握度、错题数量等元数据。 */
    fun clean(material: ReviewMaterial): ReviewQualityCleanup {
        val counter = Counter()
        val summaryLines = material.summary.lines().filterNot { isDraftLine(it) }
        counter.droppedLines += material.summary.lines().size - summaryLines.size
        val sections = ArrayList<ReviewSection>(material.sections.size)
        material.sections.forEach { section ->
            val sectionBlocks = cleanBlocks(section.blocks, counter)
            val subsections = ArrayList<ReviewSubsection>(section.subsections.size)
            section.subsections.forEach { subsection ->
                val cleaned = cleanBlocks(subsection.blocks, counter)
                if (cleaned.isNotEmpty()) {
                    subsections += subsection.copy(blocks = cleaned)
                }
            }
            if (sectionBlocks.isNotEmpty() || subsections.isNotEmpty()) {
                sections += section.copy(blocks = sectionBlocks, subsections = subsections)
            }
        }
        return ReviewQualityCleanup(
            material =
                material.copy(
                    summary = summaryLines.joinToString("\n").trim(),
                    sections = sections,
                ),
            skippedExamples = counter.skippedExamples,
            droppedLines = counter.droppedLines,
        )
    }

    private class Counter {
        var examples: Int = 0
        var skippedExamples: Int = 0
        var droppedLines: Int = 0
    }

    private fun cleanBlocks(
        blocks: List<ReviewBlock>,
        counter: Counter,
    ): List<ReviewBlock> {
        val out = ArrayList<ReviewBlock>(blocks.size)
        blocks.forEach { block ->
            if (block.style == ReviewBlockStyle.EXAMPLE) {
                if (counter.examples >= MAX_EXAMPLES ||
                    !isCompleteExample(block.lines) ||
                    hasDraftText(block.lines)
                ) {
                    counter.skippedExamples++
                    return@forEach
                }
                counter.examples++
                out += block
                return@forEach
            }
            val kept = block.lines.filterNot { isDraftLine(it) }
            counter.droppedLines += block.lines.size - kept.size
            if (kept.isNotEmpty()) out += block.copy(lines = kept)
        }
        return out
    }

    /** 例题必须同时包含非空题干、答案行与详解行。 */
    private fun isCompleteExample(lines: List<String>): Boolean {
        if (lines.size < 3 || lines.first().isBlank()) return false
        val hasAnswer = lines.any { ReviewText.isAnswerLine(it) && it.substringAfter('：', "").isNotBlank() }
        val hasDetail = lines.any { ReviewText.isDetailLine(it) && it.substringAfter('：', "").isNotBlank() }
        return hasAnswer && hasDetail
    }

    private fun hasDraftText(lines: List<String>): Boolean = lines.any { isDraftLine(it) }

    private fun isDraftLine(line: String): Boolean {
        val text = line.trim()
        if (text.isEmpty()) return false
        return DRAFT_MARKERS.any { text.contains(it) } || SELF_NEGATION.any { it.containsMatchIn(text) }
    }
}
