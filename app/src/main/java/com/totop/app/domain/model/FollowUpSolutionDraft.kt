package com.totop.app.domain.model

/**
 * 把追问里 AI 新给出的解法正文，转成可覆写错题本的结构化解答。
 *
 * 为什么需要这一步：追问的回复是**自由文本**，而错题本的 `correctPathJson` 存的是
 * `steps/finalAnswer/method` 结构。旧实现只把 `[[订正]]` 行里的答案写回，
 * 过程字段沿用拍题时的旧解答，于是出现「答案改对了、过程还是错的」——
 * 这正是学生反馈的「覆写只改个答案」。
 *
 * 口径（保守优先）：
 * - 只有明确带 `[[订正]]` / `[[核对]]` 标记、且正文里确有内容时，才产出可覆写的解答；
 * - 正文按行切成步骤：去掉数字序号与项目符号，空行丢弃，步骤从 1 连续编号；
 * - 解析不出步骤时不猜：返回 null，由 UI 明确告诉学生「这次只拿到答案，没拿到过程」，
 *   不能把一句空话写成步骤覆盖掉原来的解答；
 * - [method] 沿用拍题时的方法名——追问改的是这次的推导，不是方法体系。
 */
object FollowUpSolutionDraft {
    /** 单步最大长度：超过截断，避免一大段话挤进详情页。 */
    const val MAX_STEP_CHARS: Int = 300

    /** 最多保留的步骤数。 */
    const val MAX_STEPS: Int = 20

    /**
     * @param text 剥掉机器标记后的追问正文
     * @param answer `[[订正]]` / `[[核对]]` 行里取出的最终答案
     * @param method 拍题时解答的方法名
     * @param hasMarker 本轮是否真的带了订正/核对标记
     * @return 可覆写的解答；没有步骤或没有标记时返回 null
     */
    fun build(
        text: String,
        answer: String,
        method: String,
        hasMarker: Boolean,
    ): StandardSolution? {
        if (!hasMarker || answer.isBlank()) return null
        val steps =
            text
                .lines()
                .map { normalizeLine(it) }
                .filter { it.isNotBlank() }
                .take(MAX_STEPS)
                .mapIndexed { index, line -> SolutionStep(idx = index + 1, content = line, why = "") }
        if (steps.isEmpty()) return null
        return StandardSolution(
            steps = steps,
            finalAnswer = answer.trim(),
            method = method.trim(),
        )
    }

    /** 去掉常见的行首序号（含带圈数字）与项目符号，并裁掉超长正文。 */
    private fun normalizeLine(raw: String): String {
        var line = raw.trim()
        val prefixes = listOf("- ", "* ", "· ")
        prefixes.forEach { prefix ->
            if (line.startsWith(prefix)) line = line.removePrefix(prefix).trim()
        }
        // 带圈数字 ①②③…（U+2460 起）也算序号，模型很爱用。
        if (line.isNotEmpty() && line[0].code in CIRCLED_ONE_CODE..CIRCLED_NINE_CODE) {
            line = line.substring(1).trimStart()
        }
        val digitEnd = line.indexOfFirst { it == '.' || it == '、' || it == ')' || it == '）' }
        if (digitEnd > 0 && line.take(digitEnd).all { it.isDigit() }) {
            line = line.substring(digitEnd + 1).trim()
        }
        return if (line.length > MAX_STEP_CHARS) line.take(MAX_STEP_CHARS) + "…" else line
    }

    private const val CIRCLED_ONE_CODE: Int = 0x2460
    private const val CIRCLED_NINE_CODE: Int = 0x2468
}
