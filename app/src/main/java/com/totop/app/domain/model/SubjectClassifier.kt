package com.totop.app.domain.model

/**
 * 三视图类题目的科目修正。
 *
 * 哪些题必须归技术：
 * - 三视图、主视图、左视图、右视图、俯视图、仰视图；
 * - 正投影、轴测图识读、补画视图。
 *
 * 为什么要做成确定性规则，而不是只写在提示词里：
 * 三视图题常带尺寸、角度和计算，模型容易因为「像立体几何」而归到数学。
 * 科目一旦错了，错题本、知识点候选、掌握度和复习资料会连续串科，
 * 仅靠提示词无法保证每次都不出错，因此在识别结果落地前再做一次确定性复核。
 *
 * 规则的优先级固定为：题面命中三视图特征 -> 技术。
 * 人工改科发生在这之后，用户仍可通过错题详情的“编辑科目”覆盖自动结果。
 */
object SubjectClassifier {
    private val THREE_VIEW_MARKERS: List<String> =
        listOf(
            "三视图",
            "主视图",
            "左视图",
            "右视图",
            "俯视图",
            "仰视图",
            "正投影",
            "轴测图",
            "补画视图",
            "视图识读",
        )

    /** 修正后的科目与是否发生改动。 */
    data class Result(
        val subject: String,
        val corrected: Boolean,
        val reason: String = "",
    )

    /**
     * 根据题面强制修正科目。
     *
     * @param rawSubject 模型返回并经 [Subjects.normalize] 归一后的科目
     * @param textParts 题干、已知、设问、选项等所有可用于判定的文本
     */
    fun enforce(
        rawSubject: String,
        textParts: List<String>,
    ): Result {
        val normalized = Subjects.normalize(rawSubject)
        val joined = textParts.filter { it.isNotBlank() }.joinToString("\n")
        val marker =
            THREE_VIEW_MARKERS.firstOrNull { joined.contains(it) }
                ?: return Result(subject = normalized, corrected = false)
        if (normalized == Subjects.TECHNOLOGY) {
            return Result(subject = normalized, corrected = false)
        }
        return Result(
            subject = Subjects.TECHNOLOGY,
            corrected = true,
            reason = "题面出现“" + marker + "”，按规则归入技术科目",
        )
    }
}
