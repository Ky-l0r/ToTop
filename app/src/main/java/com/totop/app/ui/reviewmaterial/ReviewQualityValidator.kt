package com.totop.app.ui.reviewmaterial

import com.totop.app.data.prefs.LlmCredentials
import com.totop.app.data.remote.ChatMessage
import com.totop.app.data.remote.ChatRequestConfig
import com.totop.app.data.remote.JsonSalvage
import com.totop.app.data.remote.LlmChunk
import com.totop.app.data.remote.LlmError
import com.totop.app.data.remote.LlmException
import com.totop.app.data.remote.LlmTransport
import com.totop.app.data.remote.TokenUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 单道例题的复核结果。 */
data class ReviewExampleCheck(
    val index: Int,
    val passed: Boolean,
    val reason: String = "",
)

/** 例题质量复核结果。 */
sealed class ReviewQualityOutcome {
    data class Success(
        val checks: List<ReviewExampleCheck>,
        val usage: TokenUsage,
    ) : ReviewQualityOutcome()

    data class Failure(val error: LlmError) : ReviewQualityOutcome()
}

/**
 * 复习资料例题的独立质量复核。
 *
 * 这一层只接收题目、选项、解析和答案，不接收学生的原始错题。
 * 模型必须先独立判断可解性，再比对答案与解析；未通过例题由调用方跳过，
 * 不把不可解题、冲突答案或草稿式推导带进存档和 PDF。
 */
class ReviewQualityValidator(
    private val transport: LlmTransport,
) {
    suspend fun validate(
        credentials: LlmCredentials,
        systemPrompt: String,
        material: ReviewMaterial,
        requestId: String,
    ): ReviewQualityOutcome {
        val examples = collectExamples(material)
        if (examples.isEmpty()) return ReviewQualityOutcome.Success(emptyList(), TokenUsage.EMPTY)
        if (systemPrompt.isBlank()) {
            return ReviewQualityOutcome.Failure(LlmError.Unknown(detail = "质量复核提示词为空"))
        }
        val input =
            buildJsonObject {
                put("subject", material.subjectLabel)
                put(
                    "examples",
                    buildJsonArray {
                        examples.forEach { example ->
                            add(
                                buildJsonObject {
                                    put("index", example.index)
                                    put("question", example.question)
                                    put(
                                        "options",
                                        buildJsonArray {
                                            example.options.forEach { option -> add(JsonPrimitive(option)) }
                                        },
                                    )
                                    put("analysis", example.analysis)
                                    put("answer", example.answer)
                                },
                            )
                        }
                    },
                )
            }
        val config =
            ChatRequestConfig(
                model = credentials.effectiveTextModel,
                messages =
                    listOf(
                        ChatMessage.system(systemPrompt),
                        ChatMessage.user(
                            "请复核下列例题，只输出约定 JSON：\n" + input.toString(),
                        ),
                    ),
                maxTokens = QUALITY_MAX_TOKENS,
                temperature = 0.0,
                jsonObject = true,
                stream = true,
                thinkingMode = ChatRequestConfig.THINKING_DISABLED,
            )
        val buffer = StringBuilder()
        var usage = TokenUsage.EMPTY
        var streamError: LlmError? = null
        try {
            transport.stream(credentials, config, requestId + "-quality", registry = null, allowRetry = true)
                .collect { chunk ->
                    when (chunk) {
                        is LlmChunk.Delta -> buffer.append(chunk.text)
                        is LlmChunk.Finished -> usage = chunk.usage
                        is LlmChunk.Failed -> streamError = chunk.error
                        is LlmChunk.Reasoning -> Unit
                    }
                }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: LlmException) {
            return ReviewQualityOutcome.Failure(exception.error)
        }
        streamError?.let { return ReviewQualityOutcome.Failure(it) }
        val parsed = parse(buffer.toString(), examples.map { it.index })
        return when (parsed) {
            null ->
                ReviewQualityOutcome.Failure(
                    LlmError.MalformedResponse(detail = "质量复核返回的结构不完整，已阻止导出"),
                )
            else -> ReviewQualityOutcome.Success(parsed, usage)
        }
    }

    internal data class ExampleInput(
        val index: Int,
        val question: String,
        val options: List<String>,
        val analysis: String,
        val answer: String,
    )

    /** 按页面顺序抽取例题；索引与清理阶段保持一致。 */
    internal fun collectExamples(material: ReviewMaterial): List<ExampleInput> {
        val out = ArrayList<ExampleInput>()
        var index = 0

        fun addBlock(block: ReviewBlock) {
            if (block.style != ReviewBlockStyle.EXAMPLE || block.lines.isEmpty()) return
            val answer =
                block.lines.firstOrNull { ReviewText.isAnswerLine(it) }
                    ?.substringAfter('：', "").orEmpty().trim()
            val analysis =
                block.lines.drop(1)
                    .filter { ReviewText.isDetailLine(it) || ReviewText.isHintLine(it) }
                    .joinToString("\n")
            val options = block.lines.drop(1).filter { ReviewText.isOptionLine(it) }
            out += ExampleInput(index++, block.lines.first(), options, analysis, answer)
        }
        material.sections.forEach { section ->
            section.blocks.forEach(::addBlock)
            section.subsections.forEach { subsection -> subsection.blocks.forEach(::addBlock) }
        }
        return out
    }

    /** 解析复核结果；缺少任何一道题的结果都判整体失败，避免静默放行。 */
    internal fun parse(
        raw: String,
        expected: List<Int>,
    ): List<ReviewExampleCheck>? {
        val obj = JsonSalvage.parseObject(raw) ?: return null
        val array = obj["items"] as? JsonArray ?: return null
        val checks =
            array.mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val index = (item["index"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return@mapNotNull null
                val passed =
                    item.booleanOrFalse("solvable") &&
                        item.booleanOrFalse("consistent") &&
                        item.booleanOrFalse("noDraft")
                ReviewExampleCheck(
                    index = index,
                    passed = passed,
                    reason = (item["reason"] as? JsonPrimitive)?.content.orEmpty(),
                )
            }
        if (checks.map { it.index }.toSet() != expected.toSet()) return null
        return checks
    }

    private fun JsonObject.booleanOrFalse(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true

    private companion object {
        const val QUALITY_MAX_TOKENS: Int = 3072
    }
}
