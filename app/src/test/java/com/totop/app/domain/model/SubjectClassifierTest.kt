package com.totop.app.domain.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("三视图科目修正")
class SubjectClassifierTest {
    @Test
    @DisplayName("模型误判为数学时强制改为技术")
    fun correctsMathToTechnology() {
        val result =
            SubjectClassifier.enforce(
                rawSubject = "math",
                textParts = listOf("根据三视图求该几何体的体积", "主视图和俯视图如下"),
            )
        assertEquals(Subjects.TECHNOLOGY, result.subject)
        assertTrue(result.corrected)
        assertTrue(result.reason.contains("三视图"))
    }

    @Test
    @DisplayName("轴测图、正投影、补画视图同样归技术")
    fun coversTechnicalAliases() {
        listOf("轴测图", "正投影", "补画左视图", "视图识读").forEach { marker ->
            val result = SubjectClassifier.enforce("math", listOf("题目：" + marker))
            assertEquals(Subjects.TECHNOLOGY, result.subject, marker)
            assertTrue(result.corrected, marker)
        }
    }

    @Test
    @DisplayName("普通立体几何题仍归数学")
    fun leavesNormalMathUntouched() {
        val result =
            SubjectClassifier.enforce(
                rawSubject = "math",
                textParts = listOf("正方体 ABCD-A1B1C1D1 中，求异面直线所成角"),
            )
        assertEquals("math", result.subject)
        assertFalse(result.corrected)
    }

    @Test
    @DisplayName("本来就是技术时不重复告警")
    fun doesNotRewriteTechnology() {
        val result = SubjectClassifier.enforce("technology", listOf("补画三视图"))
        assertEquals(Subjects.TECHNOLOGY, result.subject)
        assertFalse(result.corrected)
        assertTrue(result.reason.isEmpty())
    }
}
