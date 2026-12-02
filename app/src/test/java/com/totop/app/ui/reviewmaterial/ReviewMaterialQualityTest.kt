package com.totop.app.ui.reviewmaterial

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("复习资料本地质量闸门")
class ReviewMaterialQualityTest {
    private fun material(blocks: List<ReviewBlock>): ReviewMaterial =
        ReviewMaterial(
            subjectLabel = "物理",
            examDate = "考前复习",
            summary = "测试",
            sections = listOf(ReviewSection(title = "受力分析", blocks = blocks)),
        )

    private fun validExample(index: Int): ReviewBlock =
        ReviewBlock(
            ReviewBlockStyle.EXAMPLE,
            listOf(
                "第 " + index + " 题：质量为 2 kg 的物体受水平恒力 4 N，由静止开始运动，求 3 s 末速度。",
                "答案：6 m/s",
                "详解：a=F/m=2 m/s^2，v=at=6 m/s，方向与恒力方向相同。",
            ),
        )

    @Test
    @DisplayName("完整例题保留")
    fun keepsCompleteExample() {
        val result = ReviewMaterialQuality.clean(material(listOf(validExample(1))))
        assertEquals(0, result.skippedExamples)
        assertTrue(result.material.isRenderable)
    }

    @Test
    @DisplayName("缺答案或缺详解的例题被跳过")
    fun skipsIncompleteExample() {
        val incomplete =
            ReviewBlock(
                ReviewBlockStyle.EXAMPLE,
                listOf("求物体的速度。", "思路：先用牛顿第二定律。"),
            )
        val result = ReviewMaterialQuality.clean(material(listOf(incomplete)))
        assertEquals(1, result.skippedExamples)
        assertFalse(result.material.isRenderable)
    }

    @Test
    @DisplayName("含自我推翻或草稿标记的例题被跳过")
    fun skipsDraftExample() {
        val draft =
            ReviewBlock(
                ReviewBlockStyle.EXAMPLE,
                listOf(
                    "物体从某高度自由下落，求时间。",
                    "答案：2 s",
                    "详解：前面算错了，重新计算一遍，结果可能不对。",
                ),
            )
        val result = ReviewMaterialQuality.clean(material(listOf(draft)))
        assertEquals(1, result.skippedExamples)
    }

    @Test
    @DisplayName("全篇最多保留 8 道例题")
    fun capsExamples() {
        val blocks = (1..10).map { validExample(it) }
        val result = ReviewMaterialQuality.clean(material(blocks))
        val kept =
            result.material.sections.sumOf { section ->
                section.blocks.count { it.style == ReviewBlockStyle.EXAMPLE } +
                    section.subsections.sumOf { subsection ->
                        subsection.blocks.count { it.style == ReviewBlockStyle.EXAMPLE }
                    }
            }
        assertEquals(8, kept)
        assertEquals(2, result.skippedExamples)
    }

    @Test
    @DisplayName("普通正文里的草稿行被删掉")
    fun dropsDraftLines() {
        val paragraph =
            ReviewBlock(
                ReviewBlockStyle.PARAGRAPH,
                listOf("先判断受力方向，再列方程。", "前面算错了，重新算一遍。", "最后检查单位。"),
            )
        val result = ReviewMaterialQuality.clean(material(listOf(paragraph)))
        assertEquals(1, result.droppedLines)
        assertEquals(2, result.material.sections.first().blocks.first().lines.size)
    }
}
