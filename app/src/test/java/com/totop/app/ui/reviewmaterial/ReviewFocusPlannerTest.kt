package com.totop.app.ui.reviewmaterial

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("掌握度优先的重点知识点")
class ReviewFocusPlannerTest {
    private fun candidates() =
        listOf(
            ReviewFocusCandidate("KP_B", "B", 62.0, 10L),
            ReviewFocusCandidate("KP_A", "A", 35.0, 5L),
            ReviewFocusCandidate("KP_C", "C", 62.0, 30L),
            ReviewFocusCandidate("KP_D", "D", 80.0, 40L),
        )

    @Test
    @DisplayName("按掌握度升序，同分按最近错题时间倒序")
    fun ordersByMastery() {
        val ordered = ReviewFocusPlanner.order(candidates())
        assertEquals(listOf("KP_A", "KP_C", "KP_B", "KP_D"), ordered.map { it.kpointId })
    }

    @Test
    @DisplayName("重点必须从最低分连续选择，不能跳到高分")
    fun rejectsSkippingWeakPoint() {
        val ordered = ReviewFocusPlanner.order(candidates())
        val errors =
            ReviewFocusPlanner.validate(
                selectedIds = listOf("KP_A", "KP_C", "KP_D"),
                ordered = ordered,
                coveredIds = setOf("KP_A", "KP_C", "KP_D"),
            )
        assertTrue(errors.any { it.contains("连续") }, errors.toString())
    }

    @Test
    @DisplayName("完整覆盖最低三个时通过")
    fun acceptsPrefix() {
        val ordered = ReviewFocusPlanner.order(candidates())
        val errors =
            ReviewFocusPlanner.validate(
                selectedIds = listOf("KP_A", "KP_C", "KP_B"),
                ordered = ordered,
                coveredIds = setOf("KP_A", "KP_C", "KP_B"),
            )
        assertTrue(errors.isEmpty(), errors.toString())
    }

    @Test
    @DisplayName("重点没有被章节覆盖时失败")
    fun rejectsMissingCoverage() {
        val ordered = ReviewFocusPlanner.order(candidates())
        val errors =
            ReviewFocusPlanner.validate(
                selectedIds = listOf("KP_A", "KP_C", "KP_B"),
                ordered = ordered,
                coveredIds = setOf("KP_A", "KP_C"),
            )
        assertTrue(errors.any { it.contains("没有被章节覆盖") }, errors.toString())
    }
}
