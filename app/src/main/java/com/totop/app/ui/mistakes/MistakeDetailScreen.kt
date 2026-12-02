package com.totop.app.ui.mistakes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.totop.app.domain.model.StudentStepStatus
import com.totop.app.ui.components.CardTone
import com.totop.app.ui.components.SurfaceCard
import com.totop.app.ui.theme.Tokens

/**
 * 错题回顾页（回答「我到底错在哪里」）。
 *
 * 版式（自上而下，与学生的疑问顺序一致）：
 * 1. 原题：题干 + 已知 + 求 + 选项 + 原图（点开可放大看细节）；
 * 2. 我当时写的：学生自己的步骤，逐条标出对/错/缺；
 * 3. 错因：AI 定位到的第一个错误 + 下次该怎么想；
 * 4. 标准解答：完整步骤与最终答案；
 * 5. 这题考的是：知识点标签。
 *
 * 与旧版的根本差别：**这是只读的回顾**，不会把学生丢进做题流程。
 * 想重做那道题，从复习入口走。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MistakeDetailScreen(
    mistakeId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MistakeDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    var editSubject by remember { mutableStateOf(false) }
    var confirmRematch by remember { mutableStateOf(false) }

    LaunchedEffect(mistakeId) { viewModel.load(mistakeId) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("错题回顾") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.detail != null) {
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除这道错题")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                state.loading -> LoadingState()
                state.errorMessage != null ->
                    ErrorState(message = state.errorMessage.orEmpty(), onRetry = { viewModel.load(mistakeId) })
                state.notFound -> EmptyState(onBack = onBack)
                else ->
                    state.detail?.let { detail ->
                        DetailContent(
                            detail = detail,
                            message = state.message,
                            rematching = state.rematchingKpoints,
                            onEditSubject = { editSubject = true },
                            onRematchKpoints = { confirmRematch = true },
                        )
                    }
            }
            // 页面级公式渲染宿主：标准解答与错因说明里都有公式，缺了它滚动后容易整片空白
            com.totop.app.ui.components.FormulaRenderHost()
        }
    }

    if (confirmDelete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这道错题？") },
            text = { Text("删除后无法恢复，相关的知识点掌握度会重新计算。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        viewModel.delete(onDone = onBack)
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }

    if (editSubject) {
        val detail = state.detail
        if (detail != null) {
            SubjectEditDialog(
                current = detail.subject,
                saving = state.savingSubject,
                onDismiss = { editSubject = false },
                onPick = { code ->
                    editSubject = false
                    viewModel.updateSubject(code)
                },
            )
        }
    }

    if (confirmRematch) {
        AlertDialog(
            onDismissRequest = { confirmRematch = false },
            title = { Text("重新匹配知识点？") },
            text = { Text("将调用模型，按当前科目重新匹配知识点；不会重算答案和错因，可能产生一次模型调用费用。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRematch = false
                        viewModel.rematchKpoints()
                    },
                ) { Text("开始匹配") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRematch = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DetailContent(
    detail: MistakeDetailUi,
    message: String?,
    rematching: Boolean,
    onEditSubject: () -> Unit,
    onRematchKpoints: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MetaRow(detail = detail, onEditSubject = onEditSubject)
        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.OnSurfaceVariant,
            )
        }
        QuestionCard(detail)
        StudentWorkCard(detail)
        ErrorCard(detail)
        SolutionCard(detail)
        KpointCard(detail = detail, rematching = rematching, onRematch = onRematchKpoints)
        Spacer(Modifier.height(16.dp))
    }
}

/** 顶部元信息：科目 · 时间 · 复发徽标；科目可人工纠正。 */
@Composable
private fun MetaRow(
    detail: MistakeDetailUi,
    onEditSubject: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = detail.subjectLabel,
            style = MaterialTheme.typography.labelLarge,
            color = Tokens.Primary,
            fontWeight = FontWeight.Medium,
        )
        IconButton(onClick = onEditSubject, modifier = Modifier.size(28.dp)) {
            Icon(
                Icons.Filled.Edit,
                contentDescription = "编辑归属科目",
                tint = Tokens.Primary,
                modifier = Modifier.size(15.dp),
            )
        }
        if (detail.grade.isNotBlank()) {
            Text(
                text = "  ·  " + detail.grade,
                style = MaterialTheme.typography.labelMedium,
                color = Tokens.OnSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        if (detail.recurrenceIndex > 1) {
            Box(
                modifier =
                    Modifier
                        .background(Tokens.ErrorContainer, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = "第 " + detail.recurrenceIndex + " 次错",
                    style = MaterialTheme.typography.labelSmall,
                    color = Tokens.Error,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** 原题卡：题干、已知、求、选项，以及可点开的原图。 */
@Composable
private fun QuestionCard(detail: MistakeDetailUi) {
    DetailSection(title = "原题") {
        if (detail.stemText.isNotBlank()) {
            com.totop.app.ui.components.FormulaText(
                text = detail.stemText,
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            Text(
                text = "（这道题没有保存题干，可能只存了图片）",
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.OnSurfaceVariant,
            )
        }
        if (detail.known.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "已知",
                style = MaterialTheme.typography.labelMedium,
                color = Tokens.OnSurfaceVariant,
            )
            detail.known.forEach { item ->
                com.totop.app.ui.components.FormulaText(
                    text = "· " + item,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (detail.ask.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            com.totop.app.ui.components.FormulaText(
                text = "求：" + detail.ask,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        if (detail.options.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            detail.options.forEach { option ->
                com.totop.app.ui.components.FormulaText(
                    text = option,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (detail.imagePaths.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            QuestionImages(paths = detail.imagePaths)
        }
    }
}

/**
 * 原图：多页题目横向翻页，点一下在页面内放大/还原。
 *
 * 这里刻意不提供「重新框选」入口：图片是拍题阶段裁剪后的成品，
 * 在这一页再框一次会得到一张和题目对不上的新图，反而破坏错题与图片的一一对应。
 * 要重框就回到拍题页重拍，这是口径决定的（见 docs/需求定稿-0.5.0.md）。
 */
@Composable
private fun QuestionImages(paths: List<String>) {
    var expanded by remember { mutableStateOf(false) }
    val pagerState = rememberPagerState(pageCount = { paths.size })
    val height = if (expanded) 480.dp else 180.dp
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(Tokens.RadiusMedium))
                .background(Tokens.SurfaceVariant)
                .clickable { expanded = !expanded },
        contentAlignment = Alignment.Center,
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { index ->
            coil.compose.AsyncImage(
                model = java.io.File(paths[index]),
                contentDescription = "第 " + (index + 1) + " 页原图",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (paths.size > 1) {
            Text(
                text = (pagerState.currentPage + 1).toString() + " / " + paths.size,
                style = MaterialTheme.typography.labelSmall,
                color = Tokens.OnSurfaceVariant,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(Tokens.Surface.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Text(
            text = if (expanded) "点一下缩小" else "点一下放大",
            style = MaterialTheme.typography.labelSmall,
            color = Tokens.OnSurfaceVariant,
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .background(Tokens.Surface.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** 「我当时写的」：逐条标出对/错/缺。 */
@Composable
private fun StudentWorkCard(detail: MistakeDetailUi) {
    DetailSection(title = "我当时写的") {
        if (!detail.hasStudentWork) {
            Text(
                text =
                    "这次没有留下解题过程，所以没法定位具体错在哪一步。" +
                        "下次先把想到的写下来，哪怕是错的，我也能看出你卡在哪儿。",
                style = MaterialTheme.typography.bodyMedium,
                color = Tokens.OnSurfaceVariant,
            )
            return@DetailSection
        }
        detail.studentSteps.forEach { step ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StepBadge(status = step.status)
                com.totop.app.ui.components.FormulaText(
                    text = step.content,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun StepBadge(status: StudentStepStatus) {
    val color =
        when (status) {
            StudentStepStatus.CORRECT -> Tokens.Success
            StudentStepStatus.WRONG -> Tokens.Error
            StudentStepStatus.MISSING -> Tokens.Warning
        }
    val label =
        when (status) {
            StudentStepStatus.CORRECT -> "对"
            StudentStepStatus.WRONG -> "错"
            StudentStepStatus.MISSING -> "缺"
        }
    Box(
        modifier = Modifier.size(20.dp).clip(CircleShape).background(color.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.Bold)
    }
}

/** 错因卡：第一个错误 + 下次怎么想。 */
@Composable
private fun ErrorCard(detail: MistakeDetailUi) {
    DetailSection(title = "错在哪里", accent = Tokens.Error) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier
                        .background(Tokens.ErrorContainer, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = detail.errorTypeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = Tokens.Error,
                    fontWeight = FontWeight.Medium,
                )
            }
            detail.firstErrorStepIdx?.let { stepIdx ->
                Text(
                    text = "  第 " + stepIdx + " 步",
                    style = MaterialTheme.typography.labelMedium,
                    color = Tokens.OnSurfaceVariant,
                )
            }
        }
        if (detail.errorExplain.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            com.totop.app.ui.components.FormulaText(
                text = detail.errorExplain,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** 标准解答卡。 */
@Composable
private fun SolutionCard(detail: MistakeDetailUi) {
    DetailSection(title = "标准解答") {
        if (detail.steps.isEmpty()) {
            Text(
                text = "这道题的详细步骤没有保存下来，只有最终答案。",
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.OnSurfaceVariant,
            )
        } else {
            detail.steps.forEach { step ->
                Column(modifier = Modifier.padding(vertical = 3.dp)) {
                    com.totop.app.ui.components.FormulaText(
                        text = step.idx.toString() + ". " + step.content,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (step.why.isNotBlank()) {
                        com.totop.app.ui.components.FormulaText(
                            text = "为什么：" + step.why,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        val answer = detail.finalAnswer.ifBlank { detail.steps.lastOrNull()?.content.orEmpty() }
        if (detail.finalAnswer.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            com.totop.app.ui.components.FormulaText(
                text = "答案：" + detail.finalAnswer,
                style =
                    MaterialTheme.typography.bodyLarge.copy(
                        color = Tokens.Primary,
                        fontWeight = FontWeight.SemiBold,
                    ),
            )
        }
        // answer 变量仅用于兜底提示，避免未使用告警
        if (detail.finalAnswer.isBlank() && answer.isBlank() && detail.steps.isNotEmpty()) {
            Text(
                text = "最终答案没有单独记录。",
                style = MaterialTheme.typography.labelSmall,
                color = Tokens.OnSurfaceVariant,
            )
        }
    }
}

/** 知识点卡：展示当前归属，并提供独立的「重新匹配知识点」入口。 */
@Composable
private fun KpointCard(
    detail: MistakeDetailUi,
    rematching: Boolean,
    onRematch: () -> Unit,
) {
    DetailSection(title = "这题考的是") {
        if (detail.kpointNames.isEmpty()) {
            Text(
                text = "暂未分配知识点。改科后可以按当前科目重新匹配。",
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.OnSurfaceVariant,
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                detail.kpointNames.forEach { name ->
                    Box(
                        modifier =
                            Modifier
                                .background(Tokens.PrimaryContainer, RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelMedium,
                            color = Tokens.Primary,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onRematch, enabled = !rematching) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
            Text(if (rematching) "  正在重新匹配…" else "  重新匹配知识点")
        }
    }
}

/** 改科弹窗：列出全部受控科目，技术明确标注含通用技术。 */
@Composable
private fun SubjectEditDialog(
    current: String,
    saving: Boolean,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑归属科目") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "只修正科目，不会删除错题；保存后旧科目的知识点关联会清除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = Tokens.OnSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                com.totop.app.domain.model.Subjects.ORDER.forEach { code ->
                    val selected = code == current
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !saving) { onPick(code) }
                                .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text =
                                if (code == com.totop.app.domain.model.Subjects.TECHNOLOGY) {
                                    "技术（含信息技术、通用技术）"
                                } else {
                                    com.totop.app.domain.model.Subjects.label(code)
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) Tokens.Primary else Tokens.OnSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Text(
                                text = "当前",
                                style = MaterialTheme.typography.labelSmall,
                                color = Tokens.Primary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 统一的分区卡片。 */
@Composable
private fun DetailSection(
    title: String,
    accent: androidx.compose.ui.graphics.Color = Tokens.OnSurfaceVariant,
    content: @Composable ColumnScope.() -> Unit,
) {
    SurfaceCard(tone = CardTone.Raised, spacing = Tokens.SpaceXs) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = accent,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(bottom = 1.dp),
        )
        content()
    }
}

@Composable
private fun LoadingState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(
            text = "正在读取这道错题…",
            style = MaterialTheme.typography.bodySmall,
            color = Tokens.OnSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = message, style = MaterialTheme.typography.bodyMedium, color = Tokens.Error)
        Button(onClick = onRetry) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(text = "  重试")
        }
    }
}

@Composable
private fun EmptyState(onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "这道错题已经不存在了（可能刚被删除）。",
            style = MaterialTheme.typography.bodyMedium,
            color = Tokens.OnSurfaceVariant,
        )
        Button(onClick = onBack) { Text("返回错题本") }
    }
}
