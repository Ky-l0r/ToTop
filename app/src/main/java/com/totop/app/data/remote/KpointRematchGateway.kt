package com.totop.app.data.remote

import com.totop.app.data.prefs.LlmCredentials
import com.totop.app.domain.model.AiKnowledgePoint
import com.totop.app.domain.model.AiQuestion
import com.totop.app.domain.model.AiSolveResultMapper
import com.totop.app.domain.model.AiStage
import com.totop.app.domain.model.AiStandardSolution
import com.totop.app.domain.model.KpointAssignment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 只重跑阶段 D：给已经入库的题目重新匹配知识点。
 *
 * 放在类外的原因：AiGateway 已经接近 detekt 的 LargeClass 阈值，
 * 而这段逻辑只服务错题改科，不属于四阶段主链路的常驻职责。
 * 仍复用同一个 [AiGateway.callStage]，因此提示词拼装、重试与 ai_trace 不会出现第二套。
 */
internal suspend fun AiGateway.assignKpointsOnly(
    credentials: LlmCredentials,
    question: AiQuestion,
    standardSolution: AiStandardSolution,
    candidates: List<CandidateKpoint>,
    requestId: String = RequestId.newId(),
): List<KpointAssignment> {
    if (!credentials.canCall) {
        throw LlmException(
            LlmError.Unknown(detail = "尚未配置模型（Base URL / API Key / 模型名），请到设置页填写"),
        )
    }
    if (candidates.isEmpty()) {
        throw LlmException(LlmError.Unknown(detail = "该科目暂无可用知识点，无法重新匹配"))
    }
    val prompt =
        promptRepository.assemble(
            StageInput.AssignKpoints(
                question = question,
                standardSolution = standardSolution,
                candidates = candidates,
            ),
            requestId = requestId,
        )
    val result =
        callStage(
            credentials = credentials,
            requestId = requestId,
            stage = AiStage.D,
            model = credentials.effectiveTextModel,
            promptVersion = prompt.promptVersion,
            prompt = prompt,
            image = null,
            maxTokens = ChatRequestConfig.MAX_TOKENS_CONCISE,
            registry = null,
            onDelta = {},
            onFirstToken = {},
        )
    val obj = AiGateway.decodeJsonObject(result.raw)
    val kpointArray = SolveWireSanitizer.sanitizeKpoints(obj["kpoints"])
    val dtos =
        kpointArray.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            AiKnowledgePoint(
                id = item.stringOrNull("id"),
                name = item.stringOrNull("name"),
                confidence = (item["confidence"] as? JsonPrimitive)?.content?.toDoubleOrNull(),
                usage = item.stringOrNull("usage"),
            )
        }
    return AiSolveResultMapper.mapKnowledgePoints(dtos)
}
