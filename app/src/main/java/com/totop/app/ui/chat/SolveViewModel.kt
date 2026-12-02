package com.totop.app.ui.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.totop.app.data.prefs.CapturePrefs
import com.totop.app.data.prefs.SecretStore
import com.totop.app.data.remote.AiGateway
import com.totop.app.data.remote.FollowUpCorrection
import com.totop.app.data.remote.FollowUpEvent
import com.totop.app.data.remote.FollowUpGateway
import com.totop.app.data.remote.FollowUpTurn
import com.totop.app.data.remote.ImportSolutionGateway
import com.totop.app.data.remote.KpointMethodGateway
import com.totop.app.data.remote.LlmCallRegistry
import com.totop.app.data.remote.LlmException
import com.totop.app.data.remote.QuickThinkGateway
import com.totop.app.data.remote.SolveContextBuilder
import com.totop.app.data.remote.SolveEvent
import com.totop.app.data.remote.SolveRequest
import com.totop.app.data.repo.ChatTurn
import com.totop.app.data.repo.MistakeRepository
import com.totop.app.data.repo.QuestionRepository
import com.totop.app.data.repo.SettingsRepository
import com.totop.app.data.repo.SolveSession
import com.totop.app.data.repo.SolveSessionRepository
import com.totop.app.domain.model.AiSolvedContent
import com.totop.app.domain.model.ErrorType
import com.totop.app.domain.model.FollowUpSolutionDraft
import com.totop.app.domain.model.HintLog
import com.totop.app.domain.model.KpointAssignment
import com.totop.app.domain.model.KpointMethod
import com.totop.app.domain.model.KpointMethodRewrite
import com.totop.app.domain.model.MethodEvidence
import com.totop.app.domain.model.MistakeRecord
import com.totop.app.domain.model.MistakeStatus
import com.totop.app.domain.model.PageRole
import com.totop.app.domain.model.Question
import com.totop.app.domain.model.QuestionDraft
import com.totop.app.domain.model.QuestionPage
import com.totop.app.domain.model.QuestionSourceType
import com.totop.app.domain.model.SolutionAsk
import com.totop.app.domain.model.SolutionAskPolicy
import com.totop.app.domain.model.StudentStepStatus
import com.totop.app.domain.model.Subjects
import com.totop.app.domain.model.TeachingMode
import com.totop.app.ml.ImagePreprocessor
import com.totop.app.ml.PreprocessResult
import com.totop.app.ml.ScanEnhance
import com.totop.app.ml.ScanLevel
import com.totop.app.util.EncodedImage
import com.totop.app.util.ImageCropResult
import com.totop.app.util.ImageCropper
import com.totop.app.util.ImageMath
import com.totop.app.util.NormalizedRect
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * 解题页 ViewModel（FR-1 / FR-2）。
 *
 * 本版的核心变化（对应真机反馈）：
 *
 * 1. **会话化**：一次「拍题 → 解答 → 追问」是**一条会话**，落盘保存。
 *    切到别的页面再回来，历史还在；还可以从会话列表点回来回顾。
 *    旧版把状态全放在内存里，页面销毁即清空，用户看到的是「一片空白的新界面」。
 * 2. **追问不再重跑整套流程**：输入框里的文字若是在已有解答之后发出的，
 *    走 [FollowUpGateway] 带上下文回答，而不是再跑一遍四阶段（那会得到一次全新解答）。
 * 3. **发送后清空输入框**：文字已经作为消息进入对话流，留在输入框里既重复又误导。
 * 4. **拍照后先框选**：拍照完成立即打开框选页，用户确认后再回到对话页写思路；
 *    不再出现「拍完直接发送」的错序流程。
 * 5. **落库与掌握度联动**：没有定位到错因时也写入错题本（作为「待复习」记录），
 *    并在写入后立刻重算相关知识点的掌握度——否则错题本与薄弱知识点永远是空的。
 */
@Suppress("TooManyFunctions", "LargeClass")
@HiltViewModel
class SolveViewModel
    @Inject
    constructor(
        @ApplicationContext private val appContext: Context,
        private val secretStore: SecretStore,
        private val gateway: AiGateway,
        private val followUpGateway: FollowUpGateway,
        private val methodGateway: KpointMethodGateway,
        private val quickThinkGateway: QuickThinkGateway,
        private val importSolutionGateway: ImportSolutionGateway,
        private val knowledgeCatalog: KnowledgeCatalogReader,
        private val questionRepository: QuestionRepository,
        private val mistakeRepository: MistakeRepository,
        private val settingsRepository: SettingsRepository,
        private val imagePreprocessor: ImagePreprocessor,
        private val imageCropper: ImageCropper,
        private val sessionRepository: SolveSessionRepository,
        private val masteryRecorder: com.totop.app.data.repo.MasteryRecorder,
        private val learnedMaterials: com.totop.app.data.repo.LearnedMaterialRepository,
        private val methodCards: com.totop.app.data.repo.KpointMethodRepository,
        private val selfCheckRepository: com.totop.app.data.repo.SelfCheckRepository,
    ) : ViewModel() {
        private val registry = LlmCallRegistry()

        // ---------- 输入侧状态 ----------

        /** 输入区阶段（只描述输入，不承载会话内容）。 */
        private val _phase = MutableStateFlow(ComposerPhase.EMPTY)
        val phase: StateFlow<ComposerPhase> = _phase.asStateFlow()

        /** 输入框草稿（学生正在敲的字）。 */
        private val _draft = MutableStateFlow(SolveDraft())
        val draft: StateFlow<SolveDraft> = _draft.asStateFlow()

        /** 拍照草稿（多页 + 框选）。 */
        private val _draftPages = MutableStateFlow<QuestionDraft>(QuestionDraft.EMPTY)
        val draftPages: StateFlow<QuestionDraft> = _draftPages.asStateFlow()

        /** 最近的图片来源，落库时写进 question.sourceType。 */
        private val lastSourceType = MutableStateFlow(QuestionSourceType.CAMERA)

        /** 本轮主图的路径与哈希，落库时写进 question。 */
        private val lastImagePath = MutableStateFlow<String?>(null)

        private val lastImageSha256 = MutableStateFlow<String?>(null)

        /**
         * 本轮**实际上传**的每一页路径（已按框选裁剪），落库时写进 question.imagePaths。
         *
         * 不能从 `_draftPages` 读：发送时草稿已经被清空（那是「发送后输入区不留图」的修法），
         * 到落库那一刻读到的永远是空列表；退回到读原始 `page.imagePath` 又会把**整页原图**
         * 写进错题本，复习与详情页于是显示未裁剪的照片。
         */
        private val lastUploadedPaths = mutableListOf<String>()

        /** 当前正在预览/框选第几页。 */
        private val _activePage = MutableStateFlow(0)
        val activePage: StateFlow<Int> = _activePage.asStateFlow()

        /** 图片处理中的提示（拍照后压缩/识别期间）。 */
        private val _processing = MutableStateFlow(false)
        val processing: StateFlow<Boolean> = _processing.asStateFlow()

        private val _networkStatus = MutableStateFlow(NetworkStatus.UNKNOWN)
        val networkStatus: StateFlow<NetworkStatus> = _networkStatus.asStateFlow()

        private val _mode = MutableStateFlow(TeachingMode.DEFAULT)
        val mode: StateFlow<TeachingMode> = _mode.asStateFlow()

        private val _modeOverridden = MutableStateFlow(false)
        val modeOverridden: StateFlow<Boolean> = _modeOverridden.asStateFlow()

        // ---------- 会话侧状态 ----------

        /** 当前会话的消息流（UI 直接渲染）。 */
        private val _messages = MutableStateFlow<List<ConversationMessage>>(emptyList())
        val messages: StateFlow<List<ConversationMessage>> = _messages.asStateFlow()

        /** 当前会话 ID；尚未建立会话时为 null。 */
        private val _sessionId = MutableStateFlow<String?>(null)
        val sessionId: StateFlow<String?> = _sessionId.asStateFlow()

        /** 导入标准答案：读到内容后先展示，确认才覆盖错题本。 */
        private val _importSolution = MutableStateFlow(ImportSolutionUi())
        val importSolution: StateFlow<ImportSolutionUi> = _importSolution.asStateFlow()

        /** 已读到、待确认的那份标准解答；确认前不落库。 */
        private var pendingImport: com.totop.app.domain.model.StandardSolution? = null

        /**
         * 追问订正后待确认覆写的那份解答。
         *
         * 与 [pendingImport] 分开存：两者的来源语义不同（AI 改主意 vs 权威答案），
         * 而且追问覆写还要把「这次的讲解」写回会话卡，留着 replyId 才找得到那条消息。
         */
        private data class PendingRewrite(
            val mistakeId: String,
            /** 新解答；过程来自追问正文（可能有），答案来自订正标记。 */
            val solution: com.totop.app.domain.model.StandardSolution,
            /** 本轮订正给出的最终答案，即使没解析出新过程也用它。 */
            val answer: String,
            val replyId: String,
            /** true 表示过程与答案一起覆写；false 表示只拿到答案、保留原过程。 */
            val fullRewrite: Boolean,
            /** 新答案与旧答案相同，只重算过一次。 */
            val unchanged: Boolean,
        )

        private var pendingRewrite: PendingRewrite? = null

        /** 追问订正的覆写确认框。 */
        private val _rewriteProposal = MutableStateFlow(RewriteProposalUi())
        val rewriteProposal: StateFlow<RewriteProposalUi> = _rewriteProposal.asStateFlow()

        /** 考场思维闪记：独立于解答卡的一块状态，随时可重新要一次。 */
        private val _quickThink = MutableStateFlow(QuickThinkUi())
        val quickThink: StateFlow<QuickThinkUi> = _quickThink.asStateFlow()

        /** 会话列表（多对话管理面板）。 */
        private val _sessions = MutableStateFlow<List<SolveSession>>(emptyList())
        val sessions: StateFlow<List<SolveSession>> = _sessions.asStateFlow()

        /** 生成中的阶段进度（仅 Solving 时有意义）。 */
        private val _stages = MutableStateFlow<List<StageProgress>>(emptyList())
        val stages: StateFlow<List<StageProgress>> = _stages.asStateFlow()

        /** 流式增量文本（追问时用于实时渲染）。 */
        private val _streamText = MutableStateFlow("")
        val streamText: StateFlow<String> = _streamText.asStateFlow()

        /** 一次性提示（保存失败、离线存档等）。 */
        private val _toast = MutableStateFlow<String?>(null)
        val toast: StateFlow<String?> = _toast.asStateFlow()

        /** 本轮的页面级告警（框选失败、某页丢失等），合并进最终提示。 */
        private val pageWarnings = mutableListOf<String>()

        /**
         * 最近一次真正发出去的题目。
         *
         * 为什么需要留存：发送后输入区会立刻清空（图片与文字都进了消息流），
         * 但「重试」还需要那份图片与题干才能重发。若继续从草稿读，
         * 重试就会拿到一份已经被清空的输入，直接失败。
         */
        private var lastSentQuestion: PreparedQuestion? = null

        /**
         * 最近一次追问的输入（含补拍页）。
         *
         * 重试时要原样重发：补拍的照片此时已经从输入区清空，
         * 若只按消息正文重发，重试就退化成一次「没有图片的追问」，
         * 模型看不到学生刚补的那张，答复自然还是原来那份。
         */
        private var lastFollowUp: FollowUpRequest? = null

        private data class FollowUpRequest(
            val text: String,
            val pages: List<PreparedPage>,
            /**
             * 留在对话流里的学生气泡。
             *
             * 与 [text] 分开的原因是「标准解法 / 其他解法」这两个菜单项：
             * 发给模型的是一段带约束的长指令，而聊天记录里应该只有一句人话。
             * 重试时也要原样还原，否则点一次重试，气泡就变成一整段指令了。
             */
            val display: String = text,
            /**
             * 是否采信回答里的 `[[订正]]` / `[[核对]]` 标记。
             *
             * 「展示另一种做法」不该改写已存的答案：新做法可能是错的，
             * 模型一旦写了订正行，错题本就被一个还没有人验证过的结论覆盖了。
             */
            val respectMarkers: Boolean = true,
            /** 发出后是否清空了输入区。重试要按原样来，不能顺手把学生正在写的东西吃掉。 */
            val clearDraft: Boolean = true,
        )

        private var solveJob: Job? = null

        private var requestId: String = ""

        /**
         * 初始化：读设置默认模式 + 刷新网络 + 载入会话列表 + 恢复最近会话。
         *
         * @param resumeLastSession 是否恢复最近一次会话。
         *   陪伴作业的「问一下 AI」进来时传 false——那种场景下用户的意图是问一道新题，
         *   恢复旧会话会让他看到上一道题的解答，误以为这次提问没生效。
         */
        fun bootstrap(resumeLastSession: Boolean = true) {
            refreshNetworkStatus()
            viewModelScope.launch {
                val stored = settingsRepository.get(SettingsRepository.Keys.MODE)
                if (!_modeOverridden.value) {
                    _mode.value = TeachingMode.fromWire(stored)
                }
                refreshSessions()
                if (!resumeLastSession) {
                    // 不恢复旧会话，同时保证输入区是干净的
                    startNewSession()
                    return@launch
                }
                // 冷启动恢复最近一次会话：用户从别的页面回来时，看到的应该是
                // 上次那一道题，而不是一片空白。这也是「切换窗口回来内容丢失」的正面修法。
                if (_sessionId.value == null) {
                    val latest = _sessions.value.firstOrNull { !it.archived }
                    if (latest != null) openSession(latest.id)
                }
            }
        }

        /** 刷新网络状态。 */
        fun refreshNetworkStatus() {
            _networkStatus.value = NetworkProbe.status(appContext)
        }

        /** 显示一次性提示。 */
        fun showToast(text: String) {
            _toast.value = text
        }

        /** 消费提示。 */
        fun dismissToast() {
            _toast.value = null
        }

        // ---------- 会话管理 ----------

        /** 重新读取会话列表。 */
        fun refreshSessions() {
            viewModelScope.launch {
                _sessions.value = runCatching { sessionRepository.all() }.getOrDefault(emptyList())
            }
        }

        /**
         * 打开一条历史会话回顾。
         *
         * 历史里的解题气泡靠 [ChatTurn.solutionJson] 还原成结构化卡片，
         * 因此重开后仍有「这题考什么 / 错在哪 / 知识点」，也能直接接着追问；
         * 老版本写下的会话没有这个快照，此时退回纯文本渲染（内容仍可读）。
         */
        fun openSession(id: String) {
            viewModelScope.launch {
                val session = runCatching { sessionRepository.byId(id) }.getOrNull() ?: return@launch
                registry.cancelAll()
                solveJob?.cancel()
                solveJob = null
                _sessionId.value = session.id
                _messages.value = SessionTurns.toMessages(session)
                _draft.value = SolveDraft()
                _draftPages.value = QuestionDraft.EMPTY
                _activePage.value = 0
                _phase.value = ComposerPhase.EMPTY
                _stages.value = emptyList()
                _streamText.value = ""
                _quickThink.value = QuickThinkUi()
                _rewriteProposal.value = RewriteProposalUi()
                pendingRewrite = null
                lastSentQuestion = null
                lastFollowUp = null
            }
        }

        /**
         * 开一条新对话。
         *
         * 这是学生点「我已理解」或顶部「+」时调用的入口：
         * 明确地把当前对话归档、清空输入区，而不是靠「再拍一张就覆盖」的隐式行为。
         *
         * 状态清理**同步**完成，只把「归档落盘」放进协程：
         * 旧实现整段都在 coroutine 里，而归档是一次挂起调用；它挂起期间用户若已经
         * 发出了新问题，恢复后紧接着的 `registry.cancelAll()` + `solveJob?.cancel()`
         * 会把刚发出的请求一起取消——这正是「新建对话后提问，AI 没有任何输出」的另一种成因。
         */
        fun startNewSession() {
            val currentId = _sessionId.value
            registry.cancelAll()
            solveJob?.cancel()
            solveJob = null
            _sessionId.value = null
            _messages.value = emptyList()
            _draft.value = SolveDraft()
            _draftPages.value = QuestionDraft.EMPTY
            _activePage.value = 0
            _phase.value = ComposerPhase.EMPTY
            _stages.value = emptyList()
            _streamText.value = ""
            _quickThink.value = QuickThinkUi()
            _rewriteProposal.value = RewriteProposalUi()
            pendingRewrite = null
            lastSentQuestion = null
            lastFollowUp = null
            viewModelScope.launch {
                if (currentId != null) {
                    runCatching { sessionRepository.setArchived(currentId, true) }
                }
                refreshSessions()
            }
        }

        /** 删除一条会话。 */
        fun deleteSession(id: String) {
            viewModelScope.launch {
                runCatching { sessionRepository.delete(id) }
                if (_sessionId.value == id) {
                    _sessionId.value = null
                    _messages.value = emptyList()
                }
                refreshSessions()
            }
        }

        /** 归档一条会话。 */
        fun archiveSession(
            id: String,
            archived: Boolean,
        ) {
            viewModelScope.launch {
                runCatching { sessionRepository.setArchived(id, archived) }
                refreshSessions()
            }
        }

        /**
         * 把当前消息流整体落盘（失败只提示，不打断阅读）。
         *
         * 会话 ID 在这里**按需生成**。
         *
         * 这是「历史对话列表永远是空的」的根因修复：旧实现只读取 [_sessionId]，
         * 全类没有任何一处给它赋值，于是每次落盘都停在第一行 return，
         * 会话文件一个都没写出来，侧边栏自然什么都不显示；
         * 用户新建对话后同样不会多出任何一条记录。
         */
        private suspend fun persistSession(subjectCode: String = "") {
            if (_messages.value.isEmpty()) return
            val id =
                _sessionId.value
                    ?: runCatching { sessionRepository.create() }
                        .getOrNull()
                        ?.also { created -> _sessionId.value = created.id }
                        ?.id
                    ?: return
            val turns = _messages.value.map { SessionTurns.toTurn(it) }
            val title = SessionTurns.titleOf(_messages.value)
            val rounds = _messages.value.count { it.fromStudent }
            val session =
                SolveSession(
                    id = id,
                    title = title,
                    subtitle = if (subjectCode.isBlank()) "" else SessionTurns.subtitleOf(subjectCode, rounds),
                    turns = turns,
                    createdAtUtc = _messages.value.firstOrNull()?.createdAtUtc ?: System.currentTimeMillis(),
                    updatedAtUtc = System.currentTimeMillis(),
                )
            runCatching { sessionRepository.save(session) }
                .onFailure { showToast("对话没能保存：" + (it.message ?: "未知原因")) }
            refreshSessions()
        }

        // ---------- 输入（多页 + 框选） ----------

        /** 相册导入：作为新的一页追加。 */
        fun importFromGallery(uri: Uri) {
            viewModelScope.launch {
                appendPage(source = QuestionSourceType.GALLERY) {
                    imagePreprocessor.preprocessFromUri(uri)
                }
            }
        }

        /**
         * 拍照产物导入（CameraX 已落到 cacheDir 的临时文件）。
         *
         * 临时文件必须等预处理读完之后才删，否则会出现「预处理还在读、文件已被删」的竞态，
         * 因此清理放在 finally 里，与读取严格同序。
         */
        fun importFromCameraFile(path: String) {
            viewModelScope.launch {
                try {
                    appendPage(source = QuestionSourceType.CAMERA) {
                        imagePreprocessor.preprocessFromFile(path)
                    }
                } finally {
                    withContext(Dispatchers.IO) { runCatching { java.io.File(path).delete() } }
                }
            }
        }

        /**
         * 追加一页：预处理 + OCR，但**不覆盖已有页**，也不直接发送。
         *
         * 与旧实现的差别：
         * 1. 旧实现每次导入都会把整个题目状态替换掉，拍第二页时第一页就丢了；
         * 2. 旧实现在这里直接进 Ready 甚至发送，跳过了「写思路」这一步。
         */
        private suspend fun appendPage(
            source: QuestionSourceType,
            preprocess: suspend () -> PreprocessResult,
        ) {
            // 记录本页来源，落库时写进 question.sourceType（相册/拍照/手输可区分）
            lastSourceType.value = source
            _processing.value = true
            try {
                when (val result = preprocess()) {
                    is PreprocessResult.Failure -> {
                        showToast(result.error.userMessage)
                    }
                    is PreprocessResult.Success -> {
                        val page =
                            QuestionPage(
                                imagePath = result.image.imagePath,
                                sha256 = result.image.sha256,
                                thumbnailPath = result.image.thumbnailPath,
                                role = if (_draftPages.value.pageCount == 0) PageRole.MAIN else PageRole.CONTINUATION,
                            )
                        _draftPages.value = _draftPages.value.add(page)
                        _activePage.value = _draftPages.value.pageCount - 1
                        if (_phase.value == ComposerPhase.EMPTY) {
                            _phase.value = ComposerPhase.READY
                        }
                    }
                }
            } finally {
                _processing.value = false
            }
        }

        /** 设置某页的框选区域；传 null 表示改用整图。 */
        fun setCrop(
            index: Int,
            rect: NormalizedRect?,
        ) {
            val draft = _draftPages.value
            val page = draft.pages.getOrNull(index) ?: return
            _draftPages.value = draft.replaceAt(index, page.copy(cropRect = rect))
        }

        /** 删除某页。 */
        fun removePage(index: Int) {
            val next = _draftPages.value.removeAt(index)
            _draftPages.value = next
            _activePage.value = _activePage.value.coerceIn(0, (next.pageCount - 1).coerceAtLeast(0))
            if (next.isEmpty && _phase.value == ComposerPhase.READY) {
                _phase.value = ComposerPhase.EMPTY
            }
        }

        /** 移动页序。 */
        fun movePage(
            from: Int,
            to: Int,
        ) {
            _draftPages.value = _draftPages.value.move(from, to)
            _activePage.value = to.coerceIn(0, (_draftPages.value.pageCount - 1).coerceAtLeast(0))
        }

        /** 选中某页进行预览。 */
        fun selectPage(index: Int) {
            _activePage.value = index.coerceIn(0, (_draftPages.value.pageCount - 1).coerceAtLeast(0))
        }

        /** 清空所有页。 */
        fun clearPages() {
            _draftPages.value = QuestionDraft.EMPTY
            _activePage.value = 0
            if (_phase.value == ComposerPhase.READY) _phase.value = ComposerPhase.EMPTY
        }

        /** 由多页草稿 + 输入框文字组装 [PreparedQuestion]。 */
        private fun buildQuestionFromDraft(): PreparedQuestion {
            val draft = _draftPages.value
            val text = _draft.value.studentProcess.trim()
            // 有图时，输入框里的文字是「解题思路」；没有图时，它只能是题目本身。
            //
            // 这是取消 OCR 之后必须补上的一条口径：无图请求没有任何视觉输入，
            // 若仍把文字当解题思路，模型拿到的题目就是空的，必然报「阶段 A 未识别出题干」。
            val hasPages = draft.pages.isNotEmpty()
            return PreparedQuestion(
                stemText = if (hasPages) _draft.value.stem.trim() else text,
                studentRawText = if (hasPages) text else "",
                pages =
                    draft.pages.map { page ->
                        PreparedPage(
                            imagePath = page.imagePath,
                            sha256 = page.sha256,
                            cropRect = page.cropRect,
                            thumbnailPath = page.thumbnailPath,
                        )
                    },
                sourceLabel = if (hasPages) "拍照" else "手输",
            )
        }

        /** 编辑题干草稿。 */
        fun updateStem(text: String) {
            _draft.update { it.copy(stem = text) }
        }

        /**
         * 编辑输入框文字。
         *
         * 注意：这里**只**更新草稿，不再同步进任何「题目状态」。
         * 旧实现把输入框文字双向绑定到 SolveUiState.Ready.question.studentRawText，
         * 导致发送后一清空输入框就把已发送的内容也一起抹掉了。
         */
        fun updateStudentProcess(text: String) {
            _draft.update { it.copy(studentProcess = text) }
        }

        // ---------- 讲解模式 ----------

        /**
         * 切换讲解模式（会话内临时覆盖，不写回设置表）。
         *
         * 从 DIRECT 切回 GUIDED 时重置「已看全解」标记，防止答案残留泄漏。
         */
        fun setMode(newMode: TeachingMode) {
            if (_mode.value == newMode) return
            _mode.value = newMode
            _modeOverridden.value = true
        }

        // ---------- 发送 / 追问 / 停止 / 重试 ----------

        /**
         * 发送：判断走「这道题的首次解答」还是「围绕这道题的继续对话」。
         *
         * 判定规则只有一条，用户可以自己总结出来：
         * **当前会话里已经有这道题的解答 → 之后的一切输入都属于这道题。**
         *
         * 为什么不再用「这一轮有没有新图」当分界：
         * 一次对话只对应一道题。用户在 AI 没看清题目时补拍一张，是补充当前题，
         * 不是换题；把它判成新题会让模型拿到一份被当成新题的截图，
         * 前半段的解答与错因全部作废，学生看到的是「我又得从头讲一遍」。
         * 换题的唯一入口是「新建对话」（或「我已理解」）。
         */
        fun send() {
            if (solveJob?.isActive == true) return
            val text = _draft.value.studentProcess.trim()
            val draftPages = _draftPages.value.pages
            if (text.isEmpty() && draftPages.isEmpty()) {
                showToast("先拍一张题，或者写下你的问题")
                return
            }
            if (hasSolutionInConversation()) {
                // 已解答过：补拍的照片作为「补充材料」一起发给模型，
                // 由视觉模型重新看清题目细节，而不是当成一道新题。
                sendFollowUp(
                    text = text,
                    supplementPages =
                        draftPages.map { page ->
                            PreparedPage(
                                imagePath = page.imagePath,
                                sha256 = page.sha256,
                                cropRect = page.cropRect,
                                thumbnailPath = page.thumbnailPath,
                            )
                        },
                )
                return
            }
            val question = buildQuestionFromDraft()
            if (!question.canSolve) {
                showToast("题目内容为空，先拍一张照片或写下题干")
                return
            }
            solveJob =
                viewModelScope.launch {
                    // 兜住所有未预期异常。
                    //
                    // viewModelScope 用的是 SupervisorJob，但 launch 里逃出来的异常仍会
                    // 交给线程的默认处理器 —— 在 Android 上就是**直接崩进程**。
                    // runSolve 里有整整一段（读图、裁剪、压缩、拼上下文）在原来的 try 之外，
                    // 一张大照片解码失败或内存不足就能把学生正在看的整页带走。
                    try {
                        runSolve(question)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (unexpected: Throwable) {
                        _phase.value = ComposerPhase.READY
                        _stages.value = emptyList()
                        showToast("处理这道题时出了点问题：" + (unexpected.message ?: unexpected.javaClass.simpleName))
                    }
                }
        }

        /** 当前会话里是否已经有解答。 */
        private fun hasSolutionInConversation(): Boolean = _messages.value.any { it.solution != null }

        /**
         * 输入框「+」菜单：要一份标准解法，或要另一种做法。
         *
         * 它走的还是追问链路（[sendFollowUp]），不是重跑四阶段：
         * 学生要的是「换个角度讲这道题」，题目、答案、错因都已经有了，
         * 再跑一遍识别与定位既费钱，也会把当前这条对话切成两半。
         *
         * 与手打追问只有三处不同，都在这里显式给定，不散落在链路里：
         * 气泡用一句人话而不是整段指令、不清空输入区、不采信回答里的订正标记。
         */
        fun requestSolution(kind: SolutionAsk) {
            val blocked =
                SolutionAskPolicy.blockedReason(
                    kind = kind,
                    hasSolution = hasSolutionInConversation(),
                    solving = solveJob?.isActive == true,
                )
            if (blocked != null) {
                showToast(blocked)
                return
            }
            sendFollowUp(
                text = kind.prompt,
                displayText = kind.bubble,
                clearDraft = false,
                respectMarkers = false,
            )
        }

        /** 取最近一次解答的上下文。 */
        private fun latestSolution(): SolutionPayload? = _messages.value.lastOrNull { it.solution != null }?.solution

        /**
         * 追问 / 补拍。
         *
         * 上下文 = 最近一次解答 + 这一轮之前的所有对话；若这一轮带了补拍照片，
         * 图片一并交给**视觉模型**，并明确告知「这是对当前题的补充，不是新题」。
         *
         * 只带最近一次解答而不是全部，是为了让模型始终围绕「当前这道题」回答。
         *
         * @param displayText 显示在对话流里的学生气泡；默认与 [text] 相同。
         *   「标准解法 / 其他解法」这类菜单提问的 [text] 是一段指令，气泡要另给一句人话。
         * @param clearDraft 发完是否清空输入区。菜单提问不清空：
         *   学生可能正在写自己的思路，点一下菜单不该把他写了一半的字吃掉。
         * @param respectMarkers 是否采信回答里的机器标记（订正 / 核对 / 小问 / 老师答案）。
         */
        private fun sendFollowUp(
            text: String,
            supplementPages: List<PreparedPage> = emptyList(),
            displayText: String = text,
            clearDraft: Boolean = true,
            respectMarkers: Boolean = true,
        ) {
            val solution = latestSolution()
            val pages = supplementPages
            val hasSupplement = pages.isNotEmpty()
            lastFollowUp =
                FollowUpRequest(
                    text = text,
                    pages = pages,
                    display = displayText,
                    respectMarkers = respectMarkers,
                    clearDraft = clearDraft,
                )
            val studentMessage =
                ConversationMessage(
                    id = UUID.randomUUID().toString(),
                    fromStudent = true,
                    // 只补拍不写字时给一条可读的说明，消息流里不能出现空气泡
                    text = displayText.ifBlank { if (hasSupplement) "补拍了一张" else "" },
                    pages = pages.map { it.imagePath },
                    createdAtUtc = System.currentTimeMillis(),
                )
            val replyId = UUID.randomUUID().toString()
            val replyMessage =
                ConversationMessage(
                    id = replyId,
                    fromStudent = false,
                    text = "",
                    streaming = true,
                    createdAtUtc = System.currentTimeMillis(),
                )
            _messages.update { it + studentMessage + replyMessage }
            // 立刻清空输入区：文字与图片都已经进入对话流，留着会让人以为没发出去
            if (clearDraft) {
                _draft.update { it.copy(studentProcess = "") }
            }
            if (hasSupplement) {
                _draftPages.value = QuestionDraft.EMPTY
                _activePage.value = 0
            }
            _phase.value = ComposerPhase.SOLVING

            requestId = UUID.randomUUID().toString()
            solveJob =
                viewModelScope.launch {
                    val credentials = secretStore.read()
                    if (!credentials.canCall) {
                        updateMessage(replyId) {
                            it.copy(
                                streaming = false,
                                errorText = NOT_CONFIGURED_MESSAGE,
                                retryable = false,
                            )
                        }
                        _phase.value = if (_draftPages.value.pageCount > 0) ComposerPhase.READY else ComposerPhase.EMPTY
                        return@launch
                    }
                    // 补拍图同样要过裁剪与增强：这一步在原来的 try 之外，
                    // 解码失败或内存不足会直接崩掉进程（追问时最容易踩到，
                    // 因为同一条对话里图片会被重复解码）。这里兜住并给出可执行提示。
                    val encoded =
                        if (hasSupplement) {
                            try {
                                encodePages(pages)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (unexpected: Throwable) {
                                updateMessage(replyId) {
                                    it.copy(
                                        streaming = false,
                                        errorText = "这张照片没能处理：" + (unexpected.message ?: "内存不足") + "，可以重拍一张或改成打字说明。",
                                        retryable = true,
                                    )
                                }
                                _phase.value =
                                    if (_draftPages.value.pageCount > 0) ComposerPhase.READY else ComposerPhase.EMPTY
                                return@launch
                            }
                        } else {
                            emptyList()
                        }
                    // 补拍的照片同样按框选裁剪后再展示：气泡里看到的必须是发出去的那张
                    if (encoded.isNotEmpty()) {
                        updateMessage(studentMessage.id) { it.copy(pages = encoded.map { page -> page.displayPath }) }
                    }
                    if (hasSupplement && encoded.isEmpty()) {
                        updateMessage(replyId) {
                            it.copy(
                                streaming = false,
                                errorText = "补拍的照片读取失败，这次没有上传。请重新拍一次，或直接打字说明。",
                                retryable = true,
                            )
                        }
                        _phase.value = ComposerPhase.EMPTY
                        return@launch
                    }
                    val context = solution?.let(::contextOfSolution).orEmpty()
                    // 追问的历史只带**最近几轮对话**，不带整份记录。
                    //
                    // 省钱的关键在这里：解题气泡的正文是一整份结构化解答
                    // （原题 + 已知 + 求 + 错因 + 标准解答 + 答案），动辄一两千字。
                    // 旧实现把它放进每一次追问的 messages 里，于是第三问、第四问的输入
                    // 会成倍增长，而模型真正需要的只是「刚才聊到哪」。
                    // 完整题目信息已经由 context 单独给出一次，不必在历史里重复。
                    val history =
                        _messages.value
                            .filter { it.id != replyId && !it.streaming }
                            .takeLast(FOLLOW_UP_HISTORY_TURNS)
                            .mapNotNull { message ->
                                // 解题气泡整条丢掉：它的内容就是 context，
                                // 再进历史等于把同一份解答付两次钱。
                                val body =
                                    when {
                                        message.solution != null -> ""
                                        else -> message.text.trim()
                                    }
                                if (body.isBlank()) {
                                    null
                                } else {
                                    FollowUpTurn(
                                        text = body.take(FOLLOW_UP_TURN_MAX_CHARS),
                                        fromStudent = message.fromStudent,
                                    )
                                }
                            }
                    val buffer = StringBuilder()
                    try {
                        followUpGateway
                            .ask(
                                credentials = credentials,
                                context = context,
                                history = history,
                                registry = registry,
                                requestId = requestId,
                                images = encoded.map { it.encoded.base64 },
                                supplementNote =
                                    if (hasSupplement) {
                                        "学生这次补拍了照片，用来补充先前那道题（可能是原题没拍清楚）。" +
                                            "请把照片里的信息与上面的题目合并理解；如果照片显示原题信息有误，" +
                                            "以照片为准修正，但**不要把它当成一道新题重新讲一遍**。"
                                    } else {
                                        ""
                                    },
                            ).collect { event ->
                                when (event) {
                                    is FollowUpEvent.Delta -> {
                                        buffer.append(event.text)
                                        _streamText.value = buffer.toString()
                                        updateMessage(replyId) { it.copy(text = buffer.toString()) }
                                    }
                                    is FollowUpEvent.Completed -> {
                                        // 回答里可能带机器标记（[[订正]] / [[核对]] / [[小问]]）：
                                        // 那些行是给客户端写库用的，不能显示给学生，也不能进下一轮上下文。
                                        onFollowUpCompleted(
                                            raw = event.text,
                                            replyId = replyId,
                                            questionId = solution?.questionId,
                                            solution = solution,
                                            supplementPages = if (hasSupplement) encoded else emptyList(),
                                            respectMarkers = respectMarkers,
                                        )
                                    }
                                    is FollowUpEvent.Failed -> {
                                        updateMessage(replyId) {
                                            it.copy(
                                                streaming = false,
                                                errorText = event.error.userMessage,
                                                retryable = event.error.isRetryable,
                                            )
                                        }
                                    }
                                }
                            }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: LlmException) {
                        updateMessage(replyId) {
                            it.copy(
                                streaming = false,
                                errorText = error.error.userMessage,
                                retryable = error.error.isRetryable,
                            )
                        }
                    } catch (throwable: Throwable) {
                        updateMessage(replyId) {
                            it.copy(
                                streaming = false,
                                errorText = "追问时出现未预期的问题：" + (throwable.message ?: throwable.javaClass.simpleName),
                                retryable = true,
                            )
                        }
                    } finally {
                        _streamText.value = ""
                        _phase.value = if (_draftPages.value.pageCount > 0) ComposerPhase.READY else ComposerPhase.EMPTY
                        persistSession(solution?.subjectCode.orEmpty())
                    }
                }
        }

        /**
         * 一轮追问结束后的收尾：剥标记、落库、必要时重识别。
         *
         * 抽出来是因为这几步都是「回答完了才发生」的副作用，留在收集流的分支里
         * 会让 [sendFollowUp] 的圈复杂度顶到阈值（detekt 30）；拆开之后三条路径
         * （订正、补小问、补拍重识别）各自有名字，读起来也更清楚。
         */
        private suspend fun onFollowUpCompleted(
            raw: String,
            replyId: String,
            questionId: String?,
            solution: SolutionPayload?,
            supplementPages: List<UploadPage>,
            respectMarkers: Boolean = true,
        ) {
            val parsed = FollowUpCorrection.parse(raw)
            updateMessage(replyId) { it.copy(text = parsed.text, streaming = false) }
            // 「标准解法 / 其他解法」只是展示另一种写法：标记行照样剥掉不显示，
            // 但一律不落库——新做法算错时，写进去的就是一个没人验证过的答案。
            if (!respectMarkers) return
            // 老师给的答案优先于一切：它不需要「重算验证」，直接写库。
            // 与 AI 结论不一致时会被标成「存疑」，因此这里不再叠加订正逻辑——
            // 两个都写会让最终答案在两条路径之间来回覆盖。
            val teacherAnswer = parsed.teacherAnswer
            if (teacherAnswer != null) {
                syncTeacherAnswer(answer = teacherAnswer, replyId = replyId)
            } else {
                // 改了口径就必须落到错题本：否则学生回头看「回顾」页，
                // 看到的还是那个被推翻的旧答案。
                parsed.correctedAnswer?.let { corrected ->
                    syncCorrection(answer = corrected, replyId = replyId, verifiedOnly = parsed.verifiedOnly)
                }
            }
            // 追问补出来的小问答案同样要落库。
            //
            // 多小问的大题第一次常常只讲清第 (1) 问，第 (2)(3) 问是追问才拿到的；
            // 这些答案原来只活在这条聊天记录里，错题本永远是残缺的，
            // 复习时看到「答案：(1)…」就以为这道题只有一问。
            if (parsed.parts.isNotEmpty()) {
                syncSupplementParts(parts = parsed.parts, replyId = replyId)
            }
            if (supplementPages.isNotEmpty()) {
                refreshQuestionFromSupplement(questionId, supplementPages)
                // 补拍截图连同这轮解析一起存档，并在回复旁给一句回执
                saveSupplementMaterial(
                    replyId = replyId,
                    text = parsed.text,
                    pages = supplementPages,
                    solution = solution,
                )
            }
        }

        /**
         * 导入标准答案：把一张答案页照片读成标准解答（0.9，口径「图即标准答案」）。
         *
         * 只读不写：读到之后先摆给学生看，确认了才覆盖错题本。
         * 导入的图**不当作学生过程**，绝不会喂给阶段 C，因此不会影响错因判定。
         */
        fun importSolutionFromUri(uri: Uri) {
            val credentials = runCatching { secretStore.read() }.getOrNull()
            if (credentials == null || !credentials.canCall) {
                showToast("还没有配置模型，先去设置里填一下")
                return
            }
            _importSolution.value = ImportSolutionUi(visible = true, loading = true)
            viewModelScope.launch {
                val page =
                    (
                        runCatching { imagePreprocessor.preprocessFromUri(uri) }.getOrNull()
                            as? com.totop.app.ml.PreprocessResult.Success
                    )?.image
                if (page == null) {
                    _importSolution.value = ImportSolutionUi(visible = true, message = "这张图读不了，换一张试试")
                    return@launch
                }
                val stem = latestSolution()?.stem.orEmpty()
                val imported =
                    runCatching {
                        importSolutionGateway.read(
                            credentials = credentials,
                            images = listOf(page.encoded),
                            stem = stem,
                            requestId = java.util.UUID.randomUUID().toString(),
                        )
                    }.getOrNull()
                if (imported == null || !imported.usable) {
                    _importSolution.value =
                        ImportSolutionUi(visible = true, message = "这张图里没读出可用的答案，换一张试试")
                    return@launch
                }
                pendingImport = imported.solution
                _importSolution.value =
                    ImportSolutionUi(
                        visible = true,
                        finalAnswer = imported.solution.finalAnswer,
                        stepCount = imported.solution.steps.size,
                        warnings = imported.warnings,
                    )
            }
        }

        /** 确认用导入的那份覆盖错题本。 */
        fun confirmImportSolution() {
            val solution = pendingImport
            if (solution == null) {
                _importSolution.value = ImportSolutionUi()
                return
            }
            val mistakeId = latestSolution()?.mistakeId
            if (mistakeId.isNullOrBlank()) {
                _importSolution.value = ImportSolutionUi()
                showToast("这道题还没进错题本，先拍题解一遍再导入答案")
                return
            }
            val payload = latestSolution()
            viewModelScope.launch {
                val ok =
                    runCatching {
                        selfCheckRepository.rewriteSolution(
                            mistakeId = mistakeId,
                            solution = solution,
                            source = com.totop.app.domain.model.SolutionSource.IMPORT,
                        )
                    }.getOrDefault(false)
                // 同时收进资料库（0.9）：导入的答案既覆盖错题本，也留一份供 AI 参考。
                // 只写 origin=import 的那一类，资料库页只展示它们，不会和自己的旧解析混在一起。
                if (ok && payload != null) {
                    val kpoint = payload.kpoints.firstOrNull()
                    runCatching {
                        learnedMaterials.save(
                            com.totop.app.domain.model.LearnedMaterial(
                                id = "",
                                subject = payload.subjectCode,
                                kpointId = kpoint?.id,
                                kpointName = kpoint?.name ?: payload.subjectLabel,
                                title = payload.title.ifBlank { payload.stem.take(MATERIAL_TITLE_CHARS) },
                                method = solution.method,
                                keySteps = solution.steps.take(MATERIAL_STEP_LIMIT).map { it.content },
                                answer = solution.finalAnswer,
                                pitfalls = emptyList(),
                                sourceLabel = "导入的标准答案",
                                imagePath = null,
                                createdAtUtc = System.currentTimeMillis(),
                                origin = com.totop.app.domain.model.MaterialOrigin.IMPORTED,
                            ),
                        )
                    }
                }
                if (ok && payload != null) {
                    val importedSteps =
                        solution.steps.map { step ->
                            SolutionStepView(idx = step.idx, content = step.content, why = step.why)
                        }
                    _messages.update { list ->
                        val updated =
                            list.map { message ->
                                val current = message.solution
                                if (current != null && current.mistakeId == mistakeId) {
                                    message.copy(
                                        solution =
                                            current.copy(
                                                steps = importedSteps,
                                                finalAnswer = solution.finalAnswer,
                                                method = solution.method.ifBlank { payload.method },
                                                fullSolutionRevealed = true,
                                                correctionContext = "",
                                            ),
                                    )
                                } else {
                                    message
                                }
                            }
                        // 导入后把完整过程再输出一次：确认框只展示答案与步数，
                        // 不追加这条消息，学生就看不到导入的步骤到底长什么样。
                        updated +
                            ConversationMessage(
                                id = UUID.randomUUID().toString(),
                                fromStudent = false,
                                text = ImportedSolutionMessage.render(solution),
                                correctionNote = "已用导入的答案覆盖错题本，并存进资料库",
                                createdAtUtc = System.currentTimeMillis(),
                            )
                    }
                    invalidateQuickThink()
                }
                pendingImport = null
                _importSolution.value = ImportSolutionUi()
                showToast(if (ok) "已用导入的答案覆盖错题本，并存进资料库" else "这条错题已被删除，没能更新")
                if (ok && payload != null) persistSession(payload.subjectCode)
            }
        }

        /** 放弃这次导入：什么都不写。 */
        fun dismissImportSolution() {
            pendingImport = null
            _importSolution.value = ImportSolutionUi()
        }

        /**
         * 要一份考场思维闪记（0.9）。
         *
         * 不重跑四阶段：输入就是当前这道题的题目与已有答案，输出是 3 至 5 条短句。
         * 失败不阻塞解答，也不清空上一次的结果——学生可能只是想再看一眼。
         */
        fun requestQuickThink() {
            val payload = latestSolution()
            if (payload == null) {
                showToast("先解一道题，再要闪记")
                return
            }
            val credentials = runCatching { secretStore.read() }.getOrNull()
            if (credentials == null || !credentials.canCall) {
                showToast("还没有配置模型，先去设置里填一下")
                return
            }
            _quickThink.value = QuickThinkUi(visible = true, loading = true)
            viewModelScope.launch {
                val correctedExplanation = payload.correctionContext
                val steps =
                    runCatching {
                        quickThinkGateway.think(
                            credentials = credentials,
                            input =
                                QuickThinkGateway.Input(
                                    subject = payload.subjectCode,
                                    stem = payload.stem,
                                    ask = payload.ask,
                                    options = payload.options,
                                    standardAnswer = payload.finalAnswer,
                                    method = if (correctedExplanation.isBlank()) payload.method else "",
                                    standardSteps =
                                        if (correctedExplanation.isBlank()) {
                                            payload.steps.map { it.content }
                                        } else {
                                            emptyList()
                                        },
                                    correctedExplanation = correctedExplanation,
                                ),
                            requestId = java.util.UUID.randomUUID().toString(),
                        )
                    }.getOrElse { emptyList() }
                _quickThink.value =
                    QuickThinkUi(
                        visible = true,
                        loading = false,
                        steps = steps,
                        message = if (steps.isEmpty()) "这次没生成出来，可以再点一次" else "",
                    )
            }
        }

        /** 关闭闪记面板：只收起界面，不清结果，下次打开还在。 */
        fun dismissQuickThink() {
            _quickThink.update { it.copy(visible = false) }
        }

        /**
         * 把这一轮解答存进「资料库」。
         *
         * 口径（2026-11-03）：资料是学生从别处攒来的解析，用来让 AI 在解题时参考。
         * 这里直接从当前解答里抽结构，而不是让用户再拍一次——他刚看到的就是想留下的那份。
         *
         * @param sourceLabel 来源标注（如「作业帮」「老师发的解析」），随资料一起存，
         *   列表里展示，提醒学生这条不是我自己的解法、可能有错
         */
        fun saveAsMaterial(
            messageId: String,
            sourceLabel: String,
        ) {
            val message = _messages.value.firstOrNull { it.id == messageId } ?: return
            val payload = message.solution ?: return
            val kpoint = payload.kpoints.firstOrNull()
            // 有截图就一并存下来：资料库里要能看到「当初是哪张图」，
            // 只有文字的资料三个月后连来源都对不上。
            val imagePath = nearestStudentImage(messageId)
            val material =
                com.totop.app.domain.model.LearnedMaterial(
                    id = "",
                    subject = payload.subjectCode,
                    kpointId = kpoint?.id,
                    kpointName = kpoint?.name ?: payload.subjectLabel,
                    title = payload.stem.take(MATERIAL_TITLE_CHARS).ifBlank { "未命名资料" },
                    method = payload.method,
                    keySteps = payload.steps.take(MATERIAL_STEP_LIMIT).map { it.content },
                    answer = payload.finalAnswer,
                    pitfalls = listOfNotNull(payload.firstError?.typeLabel?.takeIf { it.isNotBlank() }),
                    sourceLabel = sourceLabel.trim().ifBlank { "手动收录" },
                    imagePath = imagePath,
                    createdAtUtc = System.currentTimeMillis(),
                )
            viewModelScope.launch {
                val ok =
                    runCatching { learnedMaterials.save(material) }
                        .onFailure { failure -> showToast("存进资料库失败：" + (failure.message ?: "未知原因")) }
                        .isSuccess
                if (ok) {
                    // 回执写在这条消息上，而不是只在页面底部弹一下：
                    // 解答很长，学生的视线停在卡片末尾，让他往上滚去找提示是多余的操作。
                    val note =
                        if (imagePath != null) {
                            "已存入资料库（含截图）· " + material.kpointName
                        } else {
                            "已存入资料库 · " + material.kpointName
                        }
                    updateMessage(messageId) { it.copy(materialNote = note) }
                }
            }
        }

        /**
         * 找这条回复对应的学生截图。
         *
         * 从回复往上找最近一条学生消息：拍题时是原题照片，补拍时是补拍的那张。
         * 只取一张——资料库表结构里只有一个 imagePath，多图会撑破既有字段。
         */
        private fun nearestStudentImage(messageId: String): String? {
            val list = _messages.value
            val index = list.indexOfFirst { it.id == messageId }
            if (index <= 0) return null
            for (cursor in index - 1 downTo 0) {
                val candidate = list[cursor]
                if (candidate.fromStudent) return candidate.pages.lastOrNull()
                // 遇到上一条 AI 回复就停：再往前的图属于上一道题了
                if (candidate.solution != null) return null
            }
            return null
        }

        /**
         * 补拍截图在解析完成后自动入资料库。
         *
         * 为什么自动：学生会补拍一张「别人写的解析」，本意就是把它留下；
         * 旧实现什么也不做，他还得再点一次「存进资料库」，且存下来的还是模型复述的版本。
         * 这里直接用这轮回答的正文 + 补拍截图建一条资料，并在回复旁给回执。
         *
         * 只在**带图补拍**时触发：纯文字追问只是对话，不需要进资料库。
         */
        private suspend fun saveSupplementMaterial(
            replyId: String,
            text: String,
            pages: List<UploadPage>,
            solution: SolutionPayload?,
        ) {
            val body = text.trim()
            val imagePath = pages.lastOrNull()?.displayPath
            if (body.isEmpty() || imagePath == null) return
            val kpoint = solution?.kpoints?.firstOrNull()
            val material =
                com.totop.app.domain.model.LearnedMaterial(
                    id = "",
                    subject = solution?.subjectCode.orEmpty(),
                    kpointId = kpoint?.id,
                    kpointName = kpoint?.name ?: "补拍截图",
                    title = body.lineSequence().first().take(MATERIAL_TITLE_CHARS).ifBlank { "补拍截图" },
                    method = body.take(SUPPLEMENT_MATERIAL_CHARS),
                    keySteps = emptyList(),
                    answer = "",
                    pitfalls = emptyList(),
                    sourceLabel = "补拍截图",
                    imagePath = imagePath,
                    createdAtUtc = System.currentTimeMillis(),
                )
            val saved = runCatching { learnedMaterials.save(material) }.isSuccess
            if (saved) {
                updateMessage(replyId) { it.copy(materialNote = "补拍的截图已存档，解题时会作为参考") }
            }
        }

        /**
         * 学生转述了老师给的答案：直接覆盖错题本的最终答案，不质疑、不比对后拒绝。
         *
         * 为什么连「AI 认为不对」也不拦：老师说错了这件事，学生没法在本应用里裁决；
         * 而错题本如果继续显示 AI 的答案，学生复习时会把一个可能错的结论再背一遍。
         * 不一致时标成「存疑」，就是把「这笔账还没结」写在脸上，而不是替学生选一边。
         */
        private suspend fun syncTeacherAnswer(
            answer: String,
            replyId: String,
        ) {
            val payload = latestSolution() ?: return
            val mistakeId = payload.mistakeId
            if (mistakeId.isNullOrBlank()) {
                updateMessage(replyId) { it.copy(correctionNote = "老师的答案没能写进错题本：这道题当时没有入库") }
                return
            }
            val result =
                runCatching { mistakeRepository.applyTeacherAnswer(mistakeId, answer) }.getOrNull()
                    ?: com.totop.app.domain.model.TeacherAnswerResult.Ignored
            when (result) {
                com.totop.app.domain.model.TeacherAnswerResult.Written -> {
                    applyCorrectionToCards(mistakeId = mistakeId, answer = answer, replyId = replyId)
                    updateMessage(replyId) { it.copy(correctionNote = "已按老师的答案更新：" + answer) }
                }
                com.totop.app.domain.model.TeacherAnswerResult.WrittenDisputed -> {
                    applyCorrectionToCards(mistakeId = mistakeId, answer = answer, replyId = replyId)
                    updateMessage(replyId) {
                        it.copy(
                            correctionNote =
                                "已按老师的答案 " + answer + " 写入。我的解法和它不一致，这道题已标为「存疑」；" +
                                    "你可以到别的渠道找一份解析，把截图发给我，我对照它重新看一遍。",
                        )
                    }
                }
                com.totop.app.domain.model.TeacherAnswerResult.NotFound -> {
                    updateMessage(replyId) { it.copy(correctionNote = "这道题已经不在错题本里了，答案没有写入") }
                }
                com.totop.app.domain.model.TeacherAnswerResult.Ignored -> Unit
            }
        }

        /**
         * 追问里补出了某个小问的答案：追加进错题本，并同步界面上那张解答卡。
         *
         * 与 [syncCorrection] 的区别是语义：订正改的是**同一问**的结论（覆盖），
         * 这里补的是**之前没进库的另外几问**（追加）。混用会把第 (1) 问冲掉。
         *
         * 幂等由仓储保证：最终答案里已包含的答案不会重复追加。
         */
        private suspend fun syncSupplementParts(
            parts: List<com.totop.app.domain.model.SolutionPart>,
            replyId: String,
        ) {
            val payload = latestSolution() ?: return
            val mistakeId = payload.mistakeId
            if (mistakeId.isNullOrBlank()) {
                updateMessage(replyId) {
                    it.copy(correctionNote = "这次补的小问答案没能写进错题本：这道题当时没有入库")
                }
                return
            }
            val written =
                runCatching {
                    mistakeRepository.appendSolutionParts(mistakeId, parts)
                }.getOrNull() ?: false
            val labels = parts.joinToString("、") { it.label }
            if (!written) {
                updateMessage(replyId) {
                    it.copy(correctionNote = "这次补的答案没有新增：错题本里已经有这几问，或这道题已被删除")
                }
                return
            }
            updateSolution(replyId) { current ->
                val nextIdx = (current.steps.maxOfOrNull { it.idx } ?: 0) + 1
                val added =
                    parts.mapIndexed { offset, part ->
                        SolutionStepView(
                            idx = nextIdx + offset,
                            content = "（补充）" + part.label + "：" + part.answer,
                            why = "",
                        )
                    }
                val mergedAnswer =
                    if (current.finalAnswer.isBlank()) {
                        parts.joinToString("；") { it.label + "：" + it.answer }
                    } else {
                        current.finalAnswer.trimEnd('；', ';') + "；" +
                            parts.joinToString("；") { it.label + "：" + it.answer }
                    }
                current.copy(steps = current.steps + added, finalAnswer = mergedAnswer)
            }
            updateMessage(replyId) { it.copy(correctionNote = "已补进错题本：" + labels) }
        }

        /**
         * 追问里 AI 订正了最终答案：写回错题本，并同步界面上方那张解答卡。
         *
         * 为什么必须回写：错题本里的「标准解答 / 答案」是学生在复习页核对的全部依据。
         * 追问把答案从「A、C」改成「C」而库里还是「A、C」，
         * 他下次复习看到的就还是错的结论——这比不纠错更糟。
         *
         * 写不进去时不静默：气泡上给一句可执行的回执，而不是让用户以为已经同步。
         */
        private suspend fun syncCorrection(
            answer: String,
            replyId: String,
            verifiedOnly: Boolean = false,
        ) {
            val payload = latestSolution() ?: return
            val mistakeId = payload.mistakeId
            if (mistakeId.isNullOrBlank()) {
                updateMessage(replyId) {
                    it.copy(correctionNote = "这次订正没能写进错题本：这道题当时没有入库")
                }
                return
            }
            // 新解法来自这一轮追问的正文：它是学生引导后 AI 重新推出来的过程，
            // 而 stale 的 payload.steps 是拍题时的旧解答——不能用旧过程去覆盖错题本。
            val explanation = _messages.value.firstOrNull { it.id == replyId }?.text.orEmpty()
            val drafted =
                FollowUpSolutionDraft.build(
                    text = explanation,
                    answer = answer,
                    method = payload.method,
                    hasMarker = true,
                )
            pendingRewrite =
                PendingRewrite(
                    mistakeId = mistakeId,
                    solution = drafted ?: SolutionMapper.toContent(payload).standardSolution,
                    answer = answer,
                    replyId = replyId,
                    fullRewrite = drafted != null,
                    unchanged = verifiedOnly || payload.finalAnswer.trim() == answer.trim(),
                )
            // 覆写不可恢复，且这次可能是 AI 改了主意：先摆给学生确认，确认前不写库。
            _rewriteProposal.value =
                RewriteProposalUi(
                    visible = true,
                    finalAnswer = answer,
                    stepCount = drafted?.steps?.size ?: 0,
                    preview = drafted?.steps?.take(REWRITE_PREVIEW_STEPS)?.map { it.content } ?: emptyList(),
                    message =
                        if (drafted == null) {
                            "这一轮没解析出新的解题过程，确认后只会把答案改成「" + answer + "」，原来的步骤保留。"
                        } else {
                            ""
                        },
                )
        }

        /** 学生确认用追问解出的新过程与答案覆盖错题本。 */
        fun confirmRewrite() {
            val pending = pendingRewrite ?: return
            pendingRewrite = null
            _rewriteProposal.value = RewriteProposalUi()
            val solution = pending.solution.copy(finalAnswer = pending.answer)
            viewModelScope.launch {
                val updated =
                    if (pending.fullRewrite) {
                        runCatching {
                            selfCheckRepository.rewriteSolution(
                                mistakeId = pending.mistakeId,
                                solution = solution,
                                source = com.totop.app.domain.model.SolutionSource.FOLLOWUP,
                            )
                        }.getOrDefault(false)
                    } else {
                        runCatching {
                            mistakeRepository.applyCorrection(
                                mistakeId = pending.mistakeId,
                                finalAnswer = pending.answer,
                                solution = solution,
                            )
                        }.getOrDefault(false)
                    }
                if (!updated) {
                    updateMessage(pending.replyId) {
                        it.copy(correctionNote = "没能写进错题本，这道题可能已被删除")
                    }
                    return@launch
                }
                applyCorrectionToCards(
                    mistakeId = pending.mistakeId,
                    answer = solution.finalAnswer,
                    replyId = pending.replyId,
                    steps =
                        if (pending.fullRewrite) {
                            solution.steps.map { step ->
                                SolutionStepView(idx = step.idx, content = step.content, why = step.why)
                            }
                        } else {
                            null
                        },
                    method = if (pending.fullRewrite) solution.method else "",
                )
                updateMessage(pending.replyId) {
                    it.copy(
                        correctionNote =
                            if (pending.unchanged) {
                                "已按你说的重算，结论没变：" + solution.finalAnswer
                            } else {
                                "已把订正的过程与答案写进错题本 · 新答案：" + solution.finalAnswer
                            },
                    )
                }
            }
        }

        /** 学生取消覆写：错题本保持原样，气泡上给一句明确回执。 */
        fun dismissRewrite() {
            val pending = pendingRewrite ?: return
            pendingRewrite = null
            _rewriteProposal.value = RewriteProposalUi()
            updateMessage(pending.replyId) {
                it.copy(correctionNote = "已取消覆盖，错题本保持原来的解答")
            }
        }

        /** 把解答压成追问上下文。 */
        private fun contextOfSolution(solution: SolutionPayload): String =
            SolveContextBuilder.build(
                stem = solution.stem,
                known = solution.known,
                ask = solution.ask,
                steps =
                    if (solution.correctionContext.isBlank()) {
                        solution.steps.map { it.content }
                    } else {
                        solution.correctionContext.lines()
                    },
                finalAnswer = solution.finalAnswer,
                method = solution.method,
                errorTypeLabel = solution.firstError?.typeLabel.orEmpty(),
                errorExplain = solution.firstError?.explain.orEmpty(),
                correctThinking = solution.firstError?.correctThinking.orEmpty(),
            )

        /** 停止：中断 socket，保留已收到的增量。 */
        fun stop() {
            registry.cancelAll()
            solveJob?.cancel()
            solveJob = null
            _messages.update { list ->
                list.map { message ->
                    if (message.streaming) {
                        message.copy(streaming = false, errorText = "已停止本次生成")
                    } else {
                        message
                    }
                }
            }
            _streamText.value = ""
            _phase.value = if (_draftPages.value.pageCount > 0) ComposerPhase.READY else ComposerPhase.EMPTY
        }

        /** 重试：对失败的那条 AI 回复重新发起（新 requestId，避免幂等去重拦截）。 */
        fun retry() {
            val lastFailed = _messages.value.lastOrNull { it.errorText != null } ?: return
            // 追问失败：重发最后一句学生消息
            val studentBefore =
                _messages.value
                    .takeWhile { it.id != lastFailed.id }
                    .lastOrNull { it.fromStudent }
            registry.reset()
            if (hasSolutionInConversation() && studentBefore != null) {
                // 删掉失败的回复，让 sendFollowUp 重新生成
                _messages.update { list -> list.filterNot { it.id == lastFailed.id } }
                _messages.update { list -> list.filterNot { it.id == studentBefore.id } }
                val previous = lastFollowUp ?: FollowUpRequest(text = studentBefore.text, pages = emptyList())
                // 原样重发：气泡文案和「要不要采信标记」都是这一轮提问的属性，
                // 丢掉它们会让「重试看其他解法」变成一次会改写答案的普通追问。
                sendFollowUp(
                    text = previous.text,
                    supplementPages = previous.pages,
                    displayText = previous.display,
                    clearDraft = previous.clearDraft,
                    respectMarkers = previous.respectMarkers,
                )
                return
            }
            // 解题失败重试：优先用「上一次真正发出去的那份题目」。
            //
            // 为什么不能只读草稿：发送成功后输入区已按设计清空（图片与文字都进了消息流），
            // 此时从草稿组装必然得到一份空题目，重试会直接提示「题目内容为空」——
            // 用户看到的是「明明拍了题却说我什么都没拍」。
            val question = lastSentQuestion?.takeIf { it.canSolve } ?: buildQuestionFromDraft()
            if (!question.canSolve) {
                showToast("没有可以重试的题目，请重新拍一张或写下题干")
                return
            }
            _messages.update { list -> list.filterNot { it.id == lastFailed.id } }
            solveJob = viewModelScope.launch { runSolve(question) }
        }

        /** 重新提问：清空输入区，但保留对话历史（历史是用户的资产，不能随手丢）。 */
        fun askAgain() {
            registry.cancelAll()
            solveJob?.cancel()
            solveJob = null
            registry.reset()
            _draft.value = SolveDraft()
            _draftPages.value = QuestionDraft.EMPTY
            _activePage.value = 0
            _phase.value = ComposerPhase.EMPTY
            _streamText.value = ""
        }

        /** 清空全部（含输入框与会话）。 */
        fun reset() {
            askAgain()
            viewModelScope.launch { startNewSession() }
        }

        /** 引导模式：解锁下一级提示，并通过 domain 的 HintLog + Repository 写 hint_log。 */
        fun unlockNextHint(messageId: String) {
            updateSolution(messageId) { payload ->
                // 第一次点直接给到第 2 级。
                //
                // 第 1 级只有方法名（「这道题的主线是配方法」），学生看完往往还得再点一次；
                // 第 2 级才是「下一步做什么」，才是真正能让人动笔的那一级。
                // 逐级点等于逼他多点一次废话，这也是真机反馈「提示总是分三次给」的来源。
                // 但第 3 级（具体式子与展开顺序）仍然要再点一次：那是接近答案的内容，
                // 提前塞给他会把「自己先想」这一步彻底跳过。
                val target =
                    if (payload.unlockedHintLevel == 0) {
                        // 只有 1 级提示时（步骤太少）也直接给到第 1 级，不做无意义停顿
                        minOf(2, payload.hints.size)
                    } else {
                        payload.unlockedHintLevel + 1
                    }
                if (target <= payload.unlockedHintLevel || target > payload.hints.size) {
                    payload
                } else {
                    recordHint(payload.mistakeId, target)
                    payload.copy(unlockedHintLevel = target)
                }
            }
        }

        /** 引导模式：「我已想通，看全解」。 */
        fun revealFullSolution(messageId: String) {
            updateSolution(messageId) { it.copy(fullSolutionRevealed = true) }
        }

        // ---------- 主链路 ----------

        private suspend fun runSolve(question: PreparedQuestion) {
            val studentText = question.studentRawText.trim()
            // 先裁剪、再建消息。
            //
            // 顺序很关键：气泡与学生看到的图必须是**实际上传的那张**（框选后的）。
            // 旧实现把原始整页路径塞进消息，用户框完题目、抬头一看还是整页照片，
            // 自然判断「框选没生效 / 发的还是原图」——这比坐标算错更直接地造成该反馈。
            val uploadPages = encodePages(question.pages)
            val displayPages =
                uploadPages.map { it.displayPath }.ifEmpty { question.pages.map { it.imagePath } }
            val studentMessage =
                ConversationMessage(
                    id = UUID.randomUUID().toString(),
                    fromStudent = true,
                    text = studentText,
                    pages = displayPages,
                    createdAtUtc = System.currentTimeMillis(),
                )
            val replyId = UUID.randomUUID().toString()
            val replyMessage =
                ConversationMessage(
                    id = replyId,
                    fromStudent = false,
                    text = "",
                    streaming = true,
                    createdAtUtc = System.currentTimeMillis(),
                )
            _messages.update { it + studentMessage + replyMessage }
            // 发送后立刻清空输入区。
            //
            // 这是真机反馈「发送后图片还在输入框上面，看起来就像没有被发送」的直接修法：
            // 图片已经作为消息的一部分进入对话流（下面 persistAndLink 还会把它写进错题本），
            // 再在输入框里留一份，用户会误以为这次发送失败了、或者以为会重复上传。
            // 文字同理——旧版只清文字不清图片，观感上是「半发送」状态。
            lastSentQuestion = question
            _draft.update { it.copy(studentProcess = "") }
            _draftPages.value = QuestionDraft.EMPTY
            _activePage.value = 0
            _phase.value = ComposerPhase.SOLVING
            _stages.value = StageProgressMapper.initial()
            pageWarnings.clear()
            // 落库与历史都指向裁剪后的图：错题本里看到的应该就是学生框定的那道题
            lastImagePath.value = displayPages.firstOrNull()
            lastImageSha256.value = uploadPages.firstOrNull()?.encoded?.sha256 ?: question.imageSha256
            lastUploadedPaths.clear()
            lastUploadedPaths.addAll(displayPages)

            requestId = UUID.randomUUID().toString()
            val credentials = secretStore.read()
            if (!credentials.canCall) {
                updateMessage(replyId) {
                    it.copy(streaming = false, errorText = NOT_CONFIGURED_MESSAGE, retryable = false)
                }
                _phase.value = ComposerPhase.READY
                return
            }
            // 候选清单在这里只按题干文本粗筛（此时还不知道科目）；
            // 真正的「按科目收敛」发生在 [AiGateway] 阶段 A 识别出 subject 之后。
            val candidates =
                KpointCandidates.pick(
                    points = knowledgeCatalog.allPoints(),
                    haystack = question.stemText,
                )
            // 逐页裁剪并编码：框选区域在**上传前**裁掉，
            // 而不是让模型自己看整页（协议没有标准坐标字段，且裁剪更省 token、更准）。
            val encodedPages = uploadPages.map { it.encoded }
            if (question.pages.isNotEmpty() && encodedPages.isEmpty()) {
                updateMessage(replyId) {
                    it.copy(
                        streaming = false,
                        errorText = "图片读取失败，题目没有上传。请重新拍一次，或改用「相册」导入。",
                        retryable = true,
                    )
                }
                _phase.value = ComposerPhase.READY
                return
            }
            // 学生自己收集的资料：取最近若干条交给网关，由它按科目再收敛到 3 条。
            // 放在阶段 B 之前取（而不是按科目预筛）是因为此刻还不知道科目——
            // 阶段 A 识别出科目后，网关里才有依据做筛选。
            val materials =
                runCatching { learnedMaterials.recent(MATERIAL_QUERY_LIMIT) }.getOrDefault(emptyList())
            // 方法卡：按**本题粗筛出的候选知识点**召回，最多两张。
            // 与上面那条的差别就是召回锚点——对齐知识点，而不是「学生最近存了什么」。
            // 候选知识点本来就是本地纯函数算的，这里不多花一次调用。
            val methodHints =
                runCatching {
                    methodCards
                        .forCandidates(candidates.map { it.id })
                        .map { it.promptBlock() }
                }.getOrDefault(emptyList())
            val request =
                SolveRequest(
                    // ocr 字段保留为「题目文本」通道，但**不再来自 OCR**：
                    // 有图时为空（题目由视觉模型直接看图读出），无图时是用户手输的题干。
                    // 本地 OCR 已从主链路移除——它对纸质题目、公式与图表的识别损耗太大，
                    // 用它先转一遍文本反而会把「图里才有的条件」筛掉。
                    ocr =
                        com.totop.app.ml.OcrSnapshot(
                            text = question.stemText,
                            avgConfidence = if (question.stemText.isBlank()) 0.0 else 1.0,
                            hasFigure = question.hasFigure,
                            isHandwritten = question.isHandwritten,
                        ),
                    image = encodedPages.firstOrNull(),
                    extraImages = encodedPages.drop(1),
                    studentRawText = question.studentRawText,
                    candidateKpoints = candidates,
                    materials = materials,
                    methodHints = methodHints,
                    requestId = requestId,
                )
            try {
                gateway.solve(credentials = credentials, request = request, registry = registry)
                    .collect { event -> handleEvent(event, replyId) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: LlmException) {
                updateMessage(replyId) {
                    it.copy(
                        streaming = false,
                        errorText = error.error.userMessage,
                        retryable = error.error.isRetryable,
                    )
                }
            } catch (throwable: Throwable) {
                updateMessage(replyId) {
                    it.copy(
                        streaming = false,
                        errorText = "解题过程中出现未预期的问题：" + (throwable.message ?: throwable.javaClass.simpleName),
                        retryable = true,
                    )
                }
            } finally {
                _phase.value = if (_draftPages.value.pageCount > 0) ComposerPhase.READY else ComposerPhase.EMPTY
                _stages.value = emptyList()
            }
        }

        /**
         * 把各页按框选裁剪后编码为上传形态。
         *
         * 单页失败不影响其余页：题目跨页时，某一页读失败还能用剩下的页作答，
         * 只是会少看一部分内容——这种情况必须通过 warnings 告知用户，不能静默。
         */
        private suspend fun encodePages(pages: List<PreparedPage>): List<UploadPage> {
            if (pages.isEmpty()) return emptyList()
            val result = ArrayList<UploadPage>(pages.size)
            val failures = mutableListOf<Int>()
            pages.forEachIndexed { index, page ->
                val upload = buildUploadPage(page)
                if (upload == null) failures.add(index + 1) else result.add(upload)
            }
            if (failures.isNotEmpty()) {
                pageWarnings.add(
                    "第 " + failures.joinToString("、") + " 页读取失败，本次只上传了其余 " + result.size + " 页",
                )
            }
            return result
        }

        /**
         * 一页的「上传形态 + 展示路径」。
         *
         * @param encoded 真正发给模型的那张（已按框选裁剪）
         * @param displayPath 气泡与错题本要显示的图片路径。
         *        有框选时是裁剪图的落盘文件，未框选时就是原图路径。
         */
        private data class UploadPage(
            val encoded: EncodedImage,
            val displayPath: String,
        )

        /**
         * 补拍之后把错题本里的题干换成「看清新照片之后」的版本。
         *
         * 只重跑阶段 A（识题），解答与错因保持原样：补拍是同一道题的补充照片，不是换题，
         * 重跑 B 会得到一份新解答，与已有的错因、提示、复发计数全部对不上。
         *
         * 失败只提示、不改数据：错题本里留着旧题干，也比写入一份没校验过的识别结果安全。
         */
        private suspend fun refreshQuestionFromSupplement(
            questionId: String?,
            pages: List<UploadPage>,
        ) {
            if (questionId == null || pages.isEmpty()) return
            val credentials = runCatching { secretStore.read() }.getOrNull() ?: return
            if (!credentials.canCall) return
            val images = pages.map { it.encoded }
            runCatching {
                val outcome =
                    gateway.identifyOnly(
                        credentials = credentials,
                        request =
                            SolveRequest(
                                // 补拍走视觉通道，ocr 文本留空：这次要读的就是照片本身
                                ocr =
                                    com.totop.app.ml.OcrSnapshot(
                                        text = "",
                                        avgConfidence = 0.0,
                                        hasFigure = false,
                                        isHandwritten = false,
                                    ),
                                image = images.first(),
                                extraImages = images.drop(1),
                                requestId = UUID.randomUUID().toString(),
                            ),
                        registry = registry,
                    )
                val recognized = outcome.question
                questionRepository.updateRecognized(
                    questionId = questionId,
                    stemText = recognized.stem.orEmpty(),
                    known = recognized.known,
                    ask = recognized.ask.orEmpty(),
                    options = recognized.options,
                    hasFigure = recognized.hasFigure,
                    newImagePaths = pages.map { it.displayPath },
                )
            }.onSuccess { updated ->
                showToast(
                    if (updated) {
                        "已按新照片更新这道题，错题本同步了"
                    } else {
                        "照片已用于本次回答，但错题本里找不到这道题了"
                    },
                )
            }.onFailure { failure ->
                showToast("照片已用于本次回答，错题本未更新：" + (failure.message ?: "未知原因"))
            }
        }

        /**
         * 按框选裁剪、增强并编码一页。
         *
         * 三步顺序固定：**裁剪 → 扫描式增强 → 落盘 + 上传**。
         * 增强放在裁剪之后，是因为背景估计要有足够的纸面区域；放在落盘之前，
         * 是因为学生复习时看到的应该就是「清楚的那一张」，而不是灰底手机照。
         * 增强失败（解码/内存）直接退回裁剪图：宁可对比度差一点，也不能没有图。
         */
        private suspend fun buildUploadPage(page: PreparedPage): UploadPage? =
            withContext(Dispatchers.IO) {
                // 裁剪本身也可能抛异常（解码大图时的内存错误），必须兜住：
                // 这一步在旧实现里位于 try 之外，逃出去就是崩进程。
                val outcome =
                    try {
                        imageCropper.cropToJpegBytes(page.imagePath, page.cropRect)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (unexpected: Throwable) {
                        pageWarnings.add("图片处理失败（" + (unexpected.message ?: "内存不足") + "），已改用整页上传")
                        null
                    }
                val crop =
                    when (outcome) {
                        is ImageCropResult.Success -> outcome
                        is ImageCropResult.Failure -> {
                            // 裁剪失败不能静默吞掉：退回原图，但把原因记下来
                            pageWarnings.add(outcome.reason + "（已改用整页上传）")
                            val bytes =
                                runCatching { java.io.File(page.imagePath).readBytes() }.getOrNull()
                                    ?: return@withContext null
                            ImageCropResult.Success(bytes = bytes, cropped = false)
                        }
                        // 异常分支：同样退回原图；读不出来就放弃这一页
                        null -> {
                            val bytes =
                                runCatching { java.io.File(page.imagePath).readBytes() }.getOrNull()
                                    ?: return@withContext null
                            ImageCropResult.Success(bytes = bytes, cropped = false)
                        }
                    }
                // 增强强度由设置决定（关/弱/标准/强）。关闭时 toScannedJpeg 直接返回 null，
                // 走「原样上传」分支，学生能自己选「宁可糊也不要处理」。
                val scanLevel = ScanLevel.fromKey(CapturePrefs.rawLevel(appContext))
                val enhanced =
                    runCatching { ScanEnhance.toScannedJpeg(crop.bytes, scanLevel.gain) }.getOrNull()
                val bytes = enhanced ?: crop.bytes
                val sha = runCatching { ImageMath.sha256Hex(bytes) }.getOrNull() ?: return@withContext null
                // 一律按内容哈希落盘并用它展示：这样「学生框定的那块」与「复习页看到的图」
                // 是同一个文件，不再走「未框选就直接用原始整页路径」的旧分支。
                val displayPath =
                    runCatching {
                        val dir = java.io.File(appContext.filesDir, com.totop.app.ml.PreprocessPaths.IMAGE_DIR)
                        val file = java.io.File(dir, com.totop.app.ml.PreprocessPaths.fileNameFor(sha))
                        if (!file.exists()) {
                            dir.mkdirs()
                            file.writeBytes(bytes)
                        }
                        file.absolutePath
                    }.getOrDefault(page.imagePath)
                val encoded =
                    runCatching {
                        EncodedImage(
                            jpegBytes = bytes,
                            base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP),
                            width = 0,
                            height = 0,
                            sha256 = sha,
                            sourceWidth = 0,
                            sourceHeight = 0,
                            rotationDegrees = 0,
                        )
                    }.getOrNull() ?: return@withContext null
                UploadPage(encoded = encoded, displayPath = displayPath)
            }

        private fun handleEvent(
            event: SolveEvent,
            replyId: String,
        ) {
            when (event) {
                is SolveEvent.Routed -> Unit
                is SolveEvent.StageStarted ->
                    _stages.value =
                        StageProgressMapper.start(
                            _stages.value.takeIf { it.isNotEmpty() } ?: StageProgressMapper.initial(),
                            event.stage,
                            event.cached,
                        )
                is SolveEvent.FirstToken ->
                    _stages.value = StageProgressMapper.firstToken(_stages.value, event.stage, event.elapsedMs)
                is SolveEvent.Delta -> {
                    // 刻意不渲染。
                    //
                    // 阶段 A/B/C/D 的增量是**结构化 JSON**（识题字段、步骤数组、错因对象），
                    // 吐到气泡里就是一大段 `{"subject":"math","stem":...}`，
                    // 学生既读不懂也看不出进度，只会以为「AI 在乱码」。
                    // 现在解题期间只显示一个「AI 正在思考」占位，完成后一次性换成结构化解答。
                    _streamText.value = ""
                }
                is SolveEvent.StageCompleted ->
                    _stages.value = StageProgressMapper.complete(_stages.value, event.stage, event.summary)
                is SolveEvent.Completed -> onCompleted(event, replyId)
                is SolveEvent.Failed -> {
                    updateMessage(replyId) {
                        it.copy(
                            streaming = false,
                            errorText = event.error.userMessage,
                            failedStage = event.stage,
                            retryable = event.error.isRetryable,
                        )
                    }
                }
            }
        }

        private fun onCompleted(
            event: SolveEvent.Completed,
            replyId: String,
        ) {
            val content = event.content
            val payload = SolutionMapper.fromContent(content, _mode.value)
            val warnings = ArrayList<String>(event.warnings)
            warnings.addAll(pageWarnings)
            pageWarnings.clear()
            // 气泡正文（同时是会话持久化的内容）。
            //
            // 历史回顾时只拿得到这段纯文本，所以它必须自身可读：
            // 分段加小标题、步骤之间空行、每段前留出「已知 / 求 / 解答」的结构。
            // 旧实现把所有内容用单换行糊在一起，回顾时像一段没有段落的短信，
            // 这也是真机反馈「原题没有排版看着难受」的一部分。
            val summaryText =
                buildString {
                    if (payload.stem.isNotBlank()) {
                        append("【原题】\n").append(payload.stem).append('\n')
                    }
                    if (payload.known.isNotEmpty()) {
                        append("\n【已知】\n")
                        payload.known.forEach { append("· ").append(it).append('\n') }
                    }
                    if (payload.ask.isNotBlank()) {
                        append("\n【求】").append(payload.ask).append('\n')
                    }
                    payload.firstError?.let { error ->
                        append("\n【错在哪里】\n")
                        append("第 ").append(error.stepIdx).append(" 步 · ").append(error.typeLabel).append('\n')
                        append(error.explain).append('\n')
                        if (error.correctThinking.isNotBlank()) {
                            append("下次这样想：").append(error.correctThinking).append('\n')
                        }
                    }
                    if (payload.steps.isNotEmpty()) {
                        append("\n【标准解答】\n")
                        payload.steps.forEach { step ->
                            append(step.idx).append(". ").append(step.content).append('\n')
                            if (step.why.isNotBlank()) append("   为什么：").append(step.why).append('\n')
                        }
                    }
                    if (payload.finalAnswer.isNotBlank()) {
                        append("\n【答案】").append(payload.finalAnswer)
                    }
                }.trim()
            updateMessage(replyId) {
                it.copy(
                    text = summaryText,
                    streaming = false,
                    solution = payload,
                    errorText = warnings.takeIf { list -> list.isNotEmpty() }?.joinToString("；"),
                )
            }
            _streamText.value = ""
            viewModelScope.launch {
                persistAndLink(content, replyId)
                persistSession(content.question.subject)
            }
        }

        /** 更新某条消息。 */
        private fun updateMessage(
            id: String,
            block: (ConversationMessage) -> ConversationMessage,
        ) {
            _messages.update { list -> list.map { if (it.id == id) block(it) else it } }
        }

        /** 更新某条消息里的解题快照。 */
        private fun updateSolution(
            id: String,
            block: (SolutionPayload) -> SolutionPayload,
        ) {
            updateMessage(id) { message ->
                val payload = message.solution ?: return@updateMessage message
                message.copy(solution = block(payload))
            }
        }

        /**
         * 把订正同步到同一道题的所有解答卡，并保留订正后的讲解。
         *
         * 追问回复本身没有结构化解题卡，按回复 ID 更新会漏掉真正的解答卡；
         * 按错题 ID 找到卡片后再更新，答案与闪记输入才不会分叉。
         *
         * 过程覆写时 [steps] 非空：卡片步骤必须跟错题本一起换，否则学生回头看卡片
         * 仍是旧过程，点「看标准解法」又从旧步骤取上下文，等于白覆写。
         */
        private fun applyCorrectionToCards(
            mistakeId: String,
            answer: String,
            replyId: String,
            steps: List<SolutionStepView>? = null,
            method: String = "",
        ) {
            val explanation = _messages.value.firstOrNull { it.id == replyId }?.text.orEmpty()
            _messages.update { list ->
                list.map { message ->
                    val current = message.solution
                    if (current != null && current.mistakeId == mistakeId) {
                        message.copy(
                            solution =
                                current.copy(
                                    finalAnswer = answer,
                                    correctionContext = explanation,
                                    steps = steps ?: current.steps,
                                    method = method.ifBlank { current.method },
                                    fullSolutionRevealed = true,
                                ),
                        )
                    } else {
                        message
                    }
                }
            }
            invalidateQuickThink()
        }

        /** 答案或过程变化后旧闪记立即失效；下次打开必须基于当前答案重新生成。 */
        private fun invalidateQuickThink() {
            _quickThink.value = QuickThinkUi()
        }

        // ---------- 落库 ----------

        /**
         * 写入题目与错题本，并在写完后立刻重算掌握度。
         *
         * 旧实现有两处致命问题：
         * 1. `firstError == null` 时整体 return——没定位到错因就什么都不存，
         *    于是「学生没写思路」的题永远进不了错题本；
         * 2. 从不重算掌握度——错题本有数据了，但「还需要多练的知识点」全靠
         *    mastery 表，而 mastery 表只在每日 Worker 里更新，用户当天看不到任何变化。
         *
         * 这里的修复：
         * - 题目**总是**保存；
         * - 有错因就写完整错题记录；没定位到错因也写一条「待复习」记录
         *   （错因归到固定七类里的兜底项，并在解释里注明原因），保证错题本可见；
         * - 写入后立刻重算相关知识点掌握度。
         */
        @Suppress("TooGenericExceptionCaught")
        private suspend fun persistAndLink(
            content: AiSolvedContent,
            replyId: String,
        ) {
            try {
                val saved =
                    questionRepository.saveDeduplicated(
                        Question(
                            id = content.question.id,
                            subject = Subjects.normalize(content.question.subject),
                            grade = content.question.grade,
                            stemText = content.question.stemText,
                            known = content.question.known,
                            ask = content.question.ask,
                            options = content.question.options,
                            hasFigure = content.question.hasFigure,
                            // 多页题目只把第 1 页作为「主图」写入 question 表，
                            // 其余页随本次结果一起丢弃：错题本展示的是题干与错因，
                            // 多页原图不属于错题的必需属性，避免为此新增表与迁移。
                            imagePath = lastImagePath.value,
                            // 必须写入 sha256，否则 saveDeduplicated 的按图去重永远失效，
                            // 同一张图重解一次就会在错题本里多出一条重复记录。
                            imageSha256 = lastImageSha256.value,
                            // 多页题目把全部裁剪图都存下来，错题详情才能翻页看；
                            // 第 1 页仍是 imagePath（缓存与去重锚点用它）。
                            //
                            // 这里必须用 lastUploadedPaths（实际上传的裁剪图），
                            // 不能读 _draftPages：草稿在发送时已清空，读到的会是空列表，
                            // 详情页于是退回 imagePath 单图；更不能读 page.imagePath，
                            // 那是未裁剪的整页照片，正是「复习页看到原图」的来源。
                            imagePaths = lastUploadedPaths.toList(),
                            sourceType = lastSourceType.value,
                            createdAtUtc = content.question.createdAtUtc,
                        ),
                    )
                val firstError = content.firstError
                // 状态只由「有没有定位到具体错误步骤」决定（口径 2026-11-12）：
                // 定位到 → 错误；没定位到（写了过程但指不出错、什么都没写、明说不会）→ 不会。
                //
                // 为什么不再按「卷面上有没有手写」单开一档「待校对」：写了字本身不代表任何
                // 可执行的处置，而学生既然把题拍进来问，就说明这道题还没掌握。
                // 判定实现只有一处，见 MistakeStatus.decide。
                val handwritingDetected =
                    HANDWRITING_WITH_WORK.contains(content.handwriting?.lowercase().orEmpty())
                // 手写信息仍然保留，但只用于两件事：来源标注（详情页要能看出这是卷面读出来的）
                // 与兜底文案的措辞——不再参与状态判定。
                val record =
                    MistakeRecord(
                        id = UUID.randomUUID().toString(),
                        questionId = saved.question.id,
                        studentSteps = content.studentSteps,
                        firstErrorStepIdx = firstError?.stepIdx,
                        // 没有错因时用兜底类，但仍然入库：这样才能出现在错题本里
                        errorType = firstError?.type ?: ErrorType.FALLBACK,
                        // 兜底文案必须分情况：老文案一律说「没有你的解题过程」，
                        // 在新规则下会直接骗人——学生可能明明写了过程，只是没定位到错点。
                        errorExplain =
                            firstError?.explain
                                ?: if (content.sawStudentWork) {
                                    "看到了你写的过程，但没有找到明确的错误点——说明这类题的入手方式还没稳定。" +
                                        "可以再想想第一步该从哪个条件下手。"
                                } else {
                                    "这次没有看到你的解题过程，暂时无法定位具体错在哪一步。" +
                                        "补上思路再解一次，就能定位到第一个出错的步骤。"
                                },
                        correctSolution = content.standardSolution,
                        finalAnswer = content.standardSolution.finalAnswer,
                        mode = _mode.value,
                        createdAtUtc = System.currentTimeMillis(),
                        recurrenceIndex = 1,
                        status = MistakeStatus.decide(hasFirstError = firstError != null),
                        source = if (handwritingDetected) "handwriting" else "solve",
                    )
                val assignments =
                    content.kpointAssignments
                        .filter { it.hasControlledId }
                        .map {
                            KpointAssignment(
                                kpointId = it.kpointId,
                                name = it.name,
                                confidence = it.confidence,
                                usage = it.usage,
                            )
                        }
                val stored =
                    mistakeRepository.save(
                        record = record,
                        assignments = assignments,
                        recomputeRecurrence = true,
                    )
                // 落库成功后立刻重算掌握度：错题写进去了，薄弱知识点必须同步变化
                runCatching {
                    masteryRecorder.recompute(
                        kpointIds = content.kpointAssignments.map { it.kpointId },
                    )
                }
                // 归纳：把本题的方法与步骤叠进知识点方法卡（同知识点 + 同方法名只累加）。
                absorbMethodCard(content)
                updateMessage(replyId) { message ->
                    val current = message.solution ?: return@updateMessage message
                    message.copy(solution = current.copy(mistakeId = stored.id))
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                updateMessage(replyId) { message ->
                    val current = message.solution ?: return@updateMessage message
                    message.copy(
                        solution = current.copy(persistMessage = "本次结果未能写入错题本：" + (throwable.message ?: "未知原因")),
                    )
                }
            }
        }

        /**
         * 把这次解答的方法叠进「知识点通用解法卡」。
         *
         * 三处取舍：
         * 1. **只认第一个受控知识点**：一道题挂三个知识点时，方法骨架通常只属于主考点，
         *    给三个节点各写一份会让「配方法」出现在完全无关的知识点下；
         * 2. **适用条件取本题的「求」**：`ask` 就是这道题问的东西，比让模型再编一句
         *    「适用于求最值的题」更贴近事实，也不需要多一次调用；
         * 3. **失败不提示**：方法卡是增强数据，写不进去不该让本次解答看起来出错。
         *
         * 合并完成后再判断要不要整卡重写：只有在攒够样本的那一次（见 [KpointMethodRewrite]），
         * 且**放到后台协程里跑**——它是纯增强，不该让学生在解答已经出来之后
         * 还盯着输入框的转圈等它。
         */
        private suspend fun absorbMethodCard(content: AiSolvedContent) {
            val kpoint = content.kpointAssignments.firstOrNull { it.hasControlledId } ?: return
            val solution = content.standardSolution
            val steps = solution.steps.map { it.content.trim() }.filter { it.isNotBlank() }
            if (solution.method.isBlank() || steps.isEmpty()) return
            val ask = content.question.ask.trim()
            val error = content.firstError
            val evidence =
                MethodEvidence(
                    kpointId = kpoint.kpointId,
                    kpointName = kpoint.name,
                    subject = Subjects.normalize(content.question.subject),
                    name = solution.method,
                    keySteps = steps,
                    applicable = if (ask.isBlank()) "" else "题干求「" + ask.take(APPLICABLE_CHARS) + "」时",
                    pitfalls =
                        listOfNotNull(
                            error?.let { "第 " + it.stepIdx + " 步容易" + it.type.label },
                        ),
                    title = content.question.stemText.lineSequence().firstOrNull().orEmpty().take(MATERIAL_TITLE_CHARS),
                )
            val merged = runCatching { methodCards.absorb(evidence) }.getOrNull() ?: return
            if (!KpointMethodRewrite.shouldRewrite(merged.sampleCount)) return
            rewriteMethodCard(merged)
        }

        /**
         * 攒够样本后整卡重写一次（后台，不阻塞解答）。
         *
         * 为什么用 viewModelScope 而不是「等页面销毁也继续跑」的作用域：
         * 这是纯增强，一次失败或被打断的代价只是这张卡继续停在合并态，
         * 下次做同类题仍能正常召回。反过来，为了它引入应用级作用域与额外生命周期，
         * 会让这条链路多一个只在特定时机才跑的隐藏任务，更难排查。
         */
        private fun rewriteMethodCard(card: KpointMethod) {
            viewModelScope.launch {
                runCatching {
                    val credentials = secretStore.read()
                    if (!credentials.canCall) return@runCatching
                    val skeleton =
                        methodGateway.rewrite(
                            credentials = credentials,
                            card = card,
                            requestId = UUID.randomUUID().toString(),
                        ) ?: return@runCatching
                    methodCards.applyRewrite(card.id, skeleton)
                }
            }
        }

        /** 提示记录（经 domain 的 HintLog 与 Repository 接口写 hint_log）。 */
        private fun recordHint(
            mistakeId: String?,
            level: Int,
        ) {
            if (mistakeId.isNullOrBlank()) return
            viewModelScope.launch {
                runCatching {
                    mistakeRepository.addHint(
                        HintLog(
                            id = UUID.randomUUID().toString(),
                            mistakeId = mistakeId,
                            level = level,
                            createdAtUtc = System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }

        // ---------- 派生数据（供 UI 直接读取） ----------

        /**
         * 三态对齐后的学生步骤。
         *
         * 学生过程原文不完整保存在 [SolutionPayload] 里（只有错因定位结果），
         * 因此这里把定位到的那一步还原成「错误」行，其余步骤由错因说明承载。
         * 保留这个方法是为了让旧调用方与单测继续可用。
         */
        fun alignedStudentSteps(payload: SolutionPayload): List<AlignedStudentStep> =
            payload.firstError?.let { error ->
                listOf(
                    AlignedStudentStep(
                        idx = error.stepIdx,
                        content = if (error.explain.isNotBlank()) error.explain else "第 " + error.stepIdx + " 步",
                        status = StudentStepStatus.WRONG,
                        isFirstError = true,
                        errorLabel = error.typeLabel,
                    ),
                )
            }.orEmpty()

        /** 七类错因的选中状态。 */
        fun errorTypeOptions(payload: SolutionPayload): List<ErrorTypeOption> {
            val selected = ErrorType.ofLabel(payload.firstError?.typeLabel.orEmpty()) ?: ErrorType.FALLBACK
            return ErrorType.FIXED.map { type -> ErrorTypeOption(type = type, selected = type == selected) }
        }

        /** 按展示策略返回可见的最终答案；不可见时为 null。 */
        fun visibleFinalAnswer(
            payload: SolutionPayload,
            currentMode: TeachingMode,
        ): String? {
            if (!GuidePolicy.showsFinalAnswer(currentMode, payload.fullSolutionRevealed)) return null
            return payload.finalAnswer.ifBlank { null }
        }

        // ---------- 生命周期 ----------

        override fun onCleared() {
            // 页面销毁：中断所有在途 Call 并封存注册表，避免继续计费。
            // 这里必须用 cancelAllAndSeal：普通 cancelAll 只取消在途请求、注册表仍可用，
            // 而 ViewModel 销毁后不应再接受任何新调用。
            registry.cancelAllAndSeal()
            solveJob?.cancel()
            solveJob = null
            super.onCleared()
        }

        private companion object {
            /** 未配置模型时的统一提示。 */
            const val NOT_CONFIGURED_MESSAGE: String =
                "尚未配置模型（Base URL / API Key / 模型名）。请到设置页填写后再试：" +
                    "本应用不内置任何 Key，全部由你自己填写，也不经过开发者服务器。"

            /**
             * 追问时最多带几轮历史。
             *
             * 6 轮足以覆盖「老师你刚才说到哪」这类指代，再多只是在为上下文付费。
             * 完整题目信息由 context 单独给出，历史里不重复。
             */
            const val FOLLOW_UP_HISTORY_TURNS: Int = 6

            /** 单条历史消息的字符上限，防止某个超长回答把预算吃光。 */
            const val FOLLOW_UP_TURN_MAX_CHARS: Int = 400

            /** 覆写确认框里预览几步：够学生判断「是不是新解法」即可。 */
            const val REWRITE_PREVIEW_STEPS: Int = 3

            /** 阶段 A 报告的「卷面上确实写了东西」的两种取值（none 不算）。 */
            val HANDWRITING_WITH_WORK: Set<String> = setOf("partial", "full")

            /**
             * 一次解答最多取多少条资料交给网关。
             *
             * 取 6 而不是 3：网关要在识别出科目后再筛到 3 条，先取 3 条会让
             * 「最近 3 条恰好都是别的科目」时一条都用不上。
             */
            const val MATERIAL_QUERY_LIMIT: Int = 6

            /** 资料标题取题干前多少字。 */
            const val MATERIAL_TITLE_CHARS: Int = 24

            /** 方法卡「适用条件」里引用的「求」最多写多长。 */
            const val APPLICABLE_CHARS: Int = 40

            /** 一条资料最多带几步：再多就不是要点，而是整篇解析。 */
            const val MATERIAL_STEP_LIMIT: Int = 5

            /**
             * 补拍截图自动存档时，正文最多留多少字。
             *
             * 这段文字会作为「方法」进提示词，而资料块整体只截 400 字，
             * 存太多既没用，也会把别的资料挤掉。
             */
            const val SUPPLEMENT_MATERIAL_CHARS: Int = 800
        }
    }

/** 输入草稿。 */
data class SolveDraft(
    val stem: String = "",
    val studentProcess: String = "",
)

/** 三态对齐视图的展示标签。 */
internal fun AlignedStudentStep.viewLabel(): String =
    when (status) {
        StudentStepStatus.CORRECT -> "正确"
        StudentStepStatus.WRONG -> "错误"
        StudentStepStatus.MISSING -> "缺失"
    }
