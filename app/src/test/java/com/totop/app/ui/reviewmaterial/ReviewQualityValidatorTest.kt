package com.totop.app.ui.reviewmaterial

import com.totop.app.data.remote.LlmClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("例题复核结果解析")
class ReviewQualityValidatorTest {
    private val validator = ReviewQualityValidator(LlmClient())

    private fun material(): ReviewMaterial =
        ReviewMaterial(
            subjectLabel = "物理",
            examDate = "考前复习",
            summary = "测试",
            sections =
                listOf(
                    ReviewSection(
                        title = "例题",
                        blocks =
                            listOf(
                                ReviewBlock(
                                    ReviewBlockStyle.EXAMPLE,
                                    listOf(
                                        "物体从 20 m 高处自由下落，g 取 10 m/s^2，求落地时间。",
                                        "答案：2 s",
                                        "详解：由 h=1/2gt^2 得 t=2 s。",
                                    ),
                                ),
                            ),
                    ),
                ),
        )

    @Test
    @DisplayName("抽取例题时保留题面、答案和解析")
    fun collectsExample() {
        val items = validator.collectExamples(material())
        assertEquals(1, items.size)
        assertTrue(items.first().question.contains("20 m"))
        assertEquals("2 s", items.first().answer)
        assertTrue(items.first().analysis.contains("t=2 s"))
    }

    @Test
    @DisplayName("缺少任一题的结果时整体失败")
    fun rejectsMissingItem() {
        val parsed =
            validator.parse(
                """{"items":[{"index":0,"solvable":true,"consistent":true,"noDraft":true,"reason":""}]}""",
                listOf(0, 1),
            )
        assertNull(parsed)
    }

    @Test
    @DisplayName("四项全过才算通过")
    fun parsesPassAndFail() {
        val parsed =
            validator.parse(
                """{"items":[
                    {"index":0,"solvable":true,"consistent":true,"noDraft":true,"reason":""},
                    {"index":1,"solvable":true,"consistent":false,"noDraft":true,"reason":"答案与解析冲突"}
                ]}""",
                listOf(0, 1),
            )
        assertNotNull(parsed)
        assertTrue(parsed!![0].passed)
        assertTrue(!parsed[1].passed)
        assertEquals("答案与解析冲突", parsed[1].reason)
    }
}
