package com.totop.app.data.remote

import com.totop.app.domain.model.AiQuestion
import com.totop.app.domain.model.SubjectClassifier
import kotlinx.serialization.json.JsonObject

/**
 * 阶段 A 的题目解析。
 *
 * 从 AiGateway 类内挪出来，避免四阶段网关继续膨胀；逻辑与提示词契约完全一致：
 * - 先修形状，再取字段；
 * - 三视图题在落库前强制归技术；
 * - 题干为空时给出“重拍”语义的错误，而不是让后续阶段报一个无关的 JSON 错。
 */
internal fun parseStageAQuestion(
    raw: String,
    warnings: MutableList<String>,
): AiQuestion {
    val obj = SolveWireSanitizer.sanitizeQuestion(AiGateway.decodeJsonObject(raw))
    val question = toAiQuestion(obj, warnings)
    warnings.addAll(obj.stringListOr("warnings"))
    return question
}

/** 只识别链路使用的题目构造；不读取 warnings。 */
internal fun parseIdentifyQuestion(obj: JsonObject): AiQuestion = toAiQuestion(obj, null)

private fun toAiQuestion(
    obj: JsonObject,
    warnings: MutableList<String>?,
): AiQuestion {
    val stem = obj.stringOr("stem", "")
    val known = obj.stringListOr("known")
    val ask = obj.stringOr("ask", "")
    val options = obj.stringListOr("options")
    val classified =
        SubjectClassifier.enforce(
            rawSubject = obj.stringOr("subject", "math"),
            textParts = listOf(stem, ask) + known + options,
        )
    if (classified.corrected) {
        warnings?.add(classified.reason + "，已自动修正")
    }
    val question =
        AiQuestion(
            subject = classified.subject,
            grade = obj.stringOr("grade", "未知"),
            stem = stem,
            known = known,
            ask = ask,
            options = options,
            hasFigure = obj.booleanOr("hasFigure", false),
            // 题型：拿不到就按「未知」处理，不做数量校验，避免误伤老缓存
            choiceType = obj.stringOrNull("choiceType"),
            handwriting = obj.stringOrNull("handwriting"),
            handwritingText = obj.stringOrNull("handwritingText"),
            progress = obj.progressOr("progress"),
        )
    if (question.stem.isNullOrBlank()) {
        // stemEmpty 让界面给出「重拍」而不是「改输出档位/换模型」。
        throw LlmException(LlmError.MalformedResponse("阶段 A 未识别出题干", stemEmpty = true))
    }
    return question
}
