package com.totop.app.ui.reviewmaterial

/**
 * 复习资料的一个候选知识点。
 *
 * [score] 为现有掌握度算法的百分制结果，[lastMistakeAtUtc] 只用于同分排序。
 */
data class ReviewFocusCandidate(
    val kpointId: String,
    val name: String,
    val score: Double,
    val lastMistakeAtUtc: Long = 0L,
)

/**
 * 掌握度优先的重点知识点规划（纯函数，可单测）。
 *
 * 规则：
 * 1. 掌握度越低越靠前；同分按最近错题时间倒序、知识点 ID 升序，结果稳定；
 * 2. 候选充足（>=3）时，模型必须选 3 到 5 个重点；
 * 3. 重点集合必须是排序清单的前缀，不能跳过更低分知识点；
 * 4. 每个重点必须被至少一个章节覆盖。
 */
object ReviewFocusPlanner {
    /** 单份资料最多重点覆盖几个知识点。 */
    const val MAX_FOCUS: Int = 5

    /** 候选充足时的最少重点数。 */
    const val MIN_FOCUS: Int = 3

    /** 按掌握度升序排序；同分用最近错题和 ID 保证稳定。 */
    fun order(candidates: List<ReviewFocusCandidate>): List<ReviewFocusCandidate> =
        candidates
            .distinctBy { it.kpointId }
            .sortedWith(
                compareBy<ReviewFocusCandidate> { it.score }
                    .thenByDescending { it.lastMistakeAtUtc }
                    .thenBy { it.kpointId },
            )

    /**
     * 校验模型选出的重点列表。
     *
     * @return 失败原因；空表示通过
     */
    fun validate(
        selectedIds: List<String>,
        ordered: List<ReviewFocusCandidate>,
        coveredIds: Set<String>,
    ): List<String> {
        val errors = ArrayList<String>()
        val ids = selectedIds.map { it.trim() }.filter { it.isNotEmpty() }
        if (ids.size != ids.distinct().size) errors += "重点知识点存在重复"
        if (ordered.isEmpty()) {
            if (ids.isNotEmpty()) errors += "没有候选知识点却返回了重点"
            return errors
        }
        val expectedSize =
            when {
                ordered.size < MIN_FOCUS -> ordered.size
                else -> ids.size.coerceAtLeast(1)
            }
        if (ordered.size >= MIN_FOCUS && (ids.size !in MIN_FOCUS..MAX_FOCUS)) {
            errors += "重点数量必须在 " + MIN_FOCUS + " 到 " + MAX_FOCUS + " 个之间"
        }
        if (ordered.size < MIN_FOCUS && ids.size != expectedSize) {
            errors += "候选不足 3 个时必须全部覆盖"
        }
        val prefix = ordered.take(ids.size.coerceAtMost(MAX_FOCUS)).map { it.kpointId }
        if (ids != prefix) {
            errors += "重点知识点没有从掌握度最低端连续选择"
        }
        if (!coveredIds.containsAll(ids)) {
            errors += "有重点知识点没有被章节覆盖"
        }
        return errors
    }

    /** 模型未返回重点时的明确失败原因，便于重试提示。 */
    fun requiredCountHint(candidateCount: Int): String =
        if (candidateCount >= MIN_FOCUS) {
            "请选择 " + MIN_FOCUS + " 到 " + MAX_FOCUS + " 个重点知识点，且从掌握度最低的开始"
        } else {
            "请覆盖全部 " + candidateCount + " 个候选知识点"
        }
}
