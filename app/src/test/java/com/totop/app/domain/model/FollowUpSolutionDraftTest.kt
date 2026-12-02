package com.totop.app.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class FollowUpSolutionDraftTest {
    @Test
    @DisplayName("订正正文切成连续步骤，答案与方法取入参")
    fun buildSteps() {
        val text =
            "我重新算了一遍：\n" +
                "1. 先看试管口方向，朝上会让冷凝水倒流\n" +
                "2. 所以这几个装置里只有 C 合格\n"
        val solution =
            FollowUpSolutionDraft.build(
                text = text,
                answer = "C",
                method = "装置判断法",
                hasMarker = true,
            )
        assertNotNull(solution)
        // 开场白也按正文保留一行：它同样是这次新写的内容，不猜哪句是「废话」。
        assertEquals(3, solution!!.steps.size)
        assertEquals(1, solution.steps[0].idx)
        assertEquals("我重新算了一遍：", solution.steps[0].content)
        assertEquals("先看试管口方向，朝上会让冷凝水倒流", solution.steps[1].content)
        assertEquals(2, solution.steps[1].idx)
        assertEquals("C", solution.finalAnswer)
        assertEquals("装置判断法", solution.method)
    }

    @Test
    @DisplayName("没有标记或没有答案时不产出，避免猜一份解答覆盖")
    fun noMarkerNoSolution() {
        assertNull(FollowUpSolutionDraft.build("分析完了", "C", "方法", false))
        assertNull(FollowUpSolutionDraft.build("分析完了", "", "方法", true))
        assertNull(FollowUpSolutionDraft.build("", "C", "方法", true))
    }

    @Test
    @DisplayName("序号与项目符号被剥掉，空行不产生步骤")
    fun normalizeLines() {
        val solution =
            FollowUpSolutionDraft.build(
                text = "- 第一步\n\n* 第二步\n③ 第三步",
                answer = "B",
                method = "",
                hasMarker = true,
            )
        assertNotNull(solution)
        assertEquals(3, solution!!.steps.size)
        assertEquals("第一步", solution.steps[0].content)
        assertEquals("第三步", solution.steps[2].content)
    }

    @Test
    @DisplayName("单步超长截断，步骤数封顶")
    fun limits() {
        val longLine = "甲".repeat(FollowUpSolutionDraft.MAX_STEP_CHARS + 50)
        val many = (1..(FollowUpSolutionDraft.MAX_STEPS + 5)).joinToString("\n") { "第 $it 步" }
        val solution =
            FollowUpSolutionDraft.build(
                text = longLine + "\n" + many,
                answer = "A",
                method = "",
                hasMarker = true,
            )
        assertNotNull(solution)
        assertEquals(FollowUpSolutionDraft.MAX_STEPS, solution!!.steps.size)
        assertEquals(FollowUpSolutionDraft.MAX_STEP_CHARS + 1, solution.steps[0].content.length)
    }
}
