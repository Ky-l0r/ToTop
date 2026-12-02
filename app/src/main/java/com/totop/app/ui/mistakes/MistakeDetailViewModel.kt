package com.totop.app.ui.mistakes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.totop.app.data.prefs.SecretStore
import com.totop.app.data.remote.AiGateway
import com.totop.app.data.remote.CandidateKpoint
import com.totop.app.data.remote.assignKpointsOnly
import com.totop.app.domain.model.AiQuestion
import com.totop.app.domain.model.AiSolutionStep
import com.totop.app.domain.model.AiStandardSolution
import com.totop.app.domain.model.MistakeStatus
import com.totop.app.domain.model.Subjects
import com.totop.app.ui.chat.KpointCandidates
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** 错题回顾页的状态。 */
data class MistakeDetailState(
    val loading: Boolean = true,
    val detail: MistakeDetailUi? = null,
    val errorMessage: String? = null,
    val deleted: Boolean = false,
    /** 当前状态（不会 / 错误 / 存疑 / 理解），详情页可改。 */
    val status: MistakeStatus = MistakeStatus.DEFAULT,
    /** 操作反馈（改科成功、知识点重匹配失败等）。 */
    val message: String? = null,
    /** 正在保存科目。 */
    val savingSubject: Boolean = false,
    /** 正在调用模型重新匹配知识点。 */
    val rematchingKpoints: Boolean = false,
) {
    /** 是否真的找不到这道题（区别于「加载中」与「读取失败」）。 */
    val notFound: Boolean get() = !loading && detail == null && errorMessage == null
}

/**
 * 错题回顾页的 ViewModel（回答「我当时错在哪里」）。
 *
 * 与已删除的复习页（原 ReviewViewModel）的区别：
 * - 回顾是**只读**的：把当时拍的题、当时写的思路、AI 当时的判断原样摆出来；
 * - 复习是**可交互**的：按 SM-2 排期重做、记录掌握度（该功能已于 0.9.5 下线）。
 *
 * 旧实现点错题直接跳复习页，学生想「看看我错在哪」却被迫进入做题流程，
 * 两件事被混成一件——这是真机反馈里明确指出的问题。
 */
@HiltViewModel
class MistakeDetailViewModel
    @Inject
    constructor(
        private val detailGateway: MistakeDetailGateway,
        private val mistakeRepository: com.totop.app.data.repo.MistakeRepository,
        private val masteryRecorder: com.totop.app.data.repo.MasteryRecorder,
        private val questionRepository: com.totop.app.data.repo.QuestionRepository,
        private val secretStore: SecretStore,
        private val aiGateway: AiGateway,
        private val knowledgeCatalog: com.totop.app.ui.chat.KnowledgeCatalogReader,
    ) : ViewModel() {
        private val _state = MutableStateFlow(MistakeDetailState())
        val state: StateFlow<MistakeDetailState> = _state.asStateFlow()

        private var loadedId: String? = null

        /** 载入详情。重复调用同一 id 时直接返回，避免每次重组都查库。 */
        fun load(mistakeId: String) {
            if (mistakeId.isBlank()) {
                _state.value = MistakeDetailState(loading = false)
                return
            }
            if (loadedId == mistakeId && _state.value.detail != null) return
            loadedId = mistakeId
            _state.value = MistakeDetailState(loading = true)
            viewModelScope.launch {
                try {
                    val detail = detailGateway.detail(mistakeId)
                    // 状态不在 MistakeDetailUi 里（那份结构来自详情编解码，字段是给界面看的题目信息）。
                    // 这里直接读一次记录，拿到状态与来源，改动面比扩编解码小。
                    val record = runCatching { mistakeRepository.byId(mistakeId) }.getOrNull()
                    _state.value =
                        MistakeDetailState(
                            loading = false,
                            detail = detail,
                            status = record?.mistake?.status ?: MistakeStatus.DEFAULT,
                        )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _state.value =
                        MistakeDetailState(
                            loading = false,
                            errorMessage = "读取这道错题失败：" + (throwable.message ?: "未知原因"),
                        )
                }
            }
        }

        /**
         * 改状态。
         *
         * 不重算掌握度：状态只是学生的自评分类，是否计入掌握度由核对与变式决定
         * （0.6.0 第七节），在这里顺手改分数会让「理解」变成一个刷分按钮。
         */
        fun setStatus(status: MistakeStatus) {
            val detail = _state.value.detail ?: return
            if (_state.value.status == status) return
            viewModelScope.launch {
                val ok = runCatching { mistakeRepository.setStatus(detail.mistakeId, status) }.getOrDefault(false)
                if (ok) {
                    _state.value = _state.value.copy(status = status)
                } else {
                    _state.value = _state.value.copy(errorMessage = "状态没改成功，可以再点一次")
                }
            }
        }

        /**
         * 人工修正科目。
         *
         * 只改 question.subject 并清掉旧科目的知识点关联；不自动调用模型。
         * 知识点重新匹配是下面的独立操作，必须由用户再次确认。
         */
        fun updateSubject(
            subjectCode: String,
            onDone: () -> Unit = {},
        ) {
            val detail = _state.value.detail ?: return
            if (_state.value.savingSubject) return
            val normalized = Subjects.normalize(subjectCode)
            if (normalized == detail.subject) {
                onDone()
                return
            }
            _state.value = _state.value.copy(savingSubject = true, message = null)
            viewModelScope.launch {
                try {
                    val updated = questionRepository.updateSubject(detail.questionId, normalized)
                    if (!updated) {
                        _state.value =
                            _state.value.copy(
                                savingSubject = false,
                                message = "科目没有保存成功，这道题可能已不存在。",
                            )
                        return@launch
                    }
                    val oldKpoints = mistakeRepository.detachKpointsOfQuestion(detail.questionId)
                    if (oldKpoints.isNotEmpty()) {
                        runCatching { masteryRecorder.recompute(oldKpoints) }
                    }
                    _state.value =
                        _state.value.copy(
                            savingSubject = false,
                            detail = detail.copy(subject = normalized, kpointNames = emptyList()),
                            message =
                                "科目已改为" + Subjects.label(normalized) +
                                    "，后续复习资料会按新科目取材。",
                        )
                    onDone()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _state.value =
                        _state.value.copy(
                            savingSubject = false,
                            message = "修改科目失败：" + (throwable.message ?: "未知原因"),
                        )
                }
            }
        }

        /**
         * 用户确认后重新匹配当前科目的知识点。
         *
         * 这是唯一会在改科后发起模型调用的入口：不重跑答案与错因，只重跑知识点归属。
         */
        fun rematchKpoints() {
            val detail = _state.value.detail ?: return
            if (_state.value.rematchingKpoints) return
            _state.value = _state.value.copy(rematchingKpoints = true, message = null)
            viewModelScope.launch {
                try {
                    val credentials = secretStore.read()
                    if (!credentials.canCall) {
                        _state.value =
                            _state.value.copy(
                                rematchingKpoints = false,
                                message = "还没配置模型，无法重新匹配知识点。",
                            )
                        return@launch
                    }
                    val subject = Subjects.normalize(detail.subject)
                    val points = knowledgeCatalog.allPoints()
                    val candidates =
                        KpointCandidates.pick(
                            points = points,
                            haystack = detail.stemText + "\n" + detail.ask,
                            subject = subject,
                        )
                    if (candidates.isEmpty()) {
                        _state.value =
                            _state.value.copy(
                                rematchingKpoints = false,
                                message = "该科目暂无可用知识点，暂时无法重新匹配。",
                            )
                        return@launch
                    }
                    val assignments =
                        aiGateway.assignKpointsOnly(
                            credentials = credentials,
                            question =
                                AiQuestion(
                                    subject = subject,
                                    grade = detail.grade,
                                    stem = detail.stemText,
                                    known = detail.known,
                                    ask = detail.ask,
                                    options = detail.options,
                                ),
                            standardSolution =
                                AiStandardSolution(
                                    steps =
                                        detail.steps.map { step ->
                                            AiSolutionStep(idx = step.idx, content = step.content, why = step.why)
                                        },
                                    finalAnswer = detail.finalAnswer,
                                    method = detail.method,
                                ),
                            candidates =
                                candidates.map { candidate ->
                                    CandidateKpoint(
                                        id = candidate.id,
                                        name = candidate.name,
                                        chapter = candidate.chapter,
                                        subject = subject,
                                    )
                                },
                            requestId = UUID.randomUUID().toString(),
                        )
                    if (assignments.isEmpty()) {
                        _state.value =
                            _state.value.copy(
                                rematchingKpoints = false,
                                message = "模型没有匹配到合适知识点，本题暂时保持未分配。",
                            )
                        return@launch
                    }
                    mistakeRepository.updateKpoints(
                        mistakeId = detail.mistakeId,
                        assignments = assignments,
                    )
                    masteryRecorder.recompute(assignments.map { it.kpointId })
                    val refreshed = detailGateway.detail(detail.mistakeId) ?: detail
                    _state.value =
                        _state.value.copy(
                            rematchingKpoints = false,
                            detail = refreshed,
                            message = "已重新匹配 " + assignments.size + " 个知识点。",
                        )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _state.value =
                        _state.value.copy(
                            rematchingKpoints = false,
                            message = "重新匹配失败：" + (throwable.message ?: "未知原因"),
                        )
                }
            }
        }

        /**
         * 删除这道错题。
         *
         * 删除后重算相关知识点掌握度：错题减少会改变正确率，
         * 若不重算，薄弱知识点会一直挂着已经删掉的题。
         */
        fun delete(onDone: () -> Unit) {
            val detail = _state.value.detail ?: return
            viewModelScope.launch {
                try {
                    mistakeRepository.delete(detail.mistakeId)
                    runCatching { masteryRecorder.recompute(kpointIds = emptyList()) }
                    _state.value = _state.value.copy(deleted = true)
                    onDone()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    _state.value =
                        _state.value.copy(errorMessage = "删除失败：" + (throwable.message ?: "未知原因"))
                }
            }
        }
    }
