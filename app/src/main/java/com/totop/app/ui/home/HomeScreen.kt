package com.totop.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.totop.app.ui.common.SkeletonList
import com.totop.app.ui.components.CardTone
import com.totop.app.ui.components.SurfaceCard
import com.totop.app.ui.theme.Tokens
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * 默认首页：启动即进入。
 *
 * 信息架构（参考主流学习类 App 的浏览顺序，不复制其视觉）：
 * 1. 顶部问候 + 当天日期与今日复习进度；
 * 2. 学习概览卡：最近错题 / 还需要多练的知识点 / 待复习；
 * 3. 快捷入口四宫格；
 * 4. 最近学习记录与推荐复习。
 *
 * 文案全部口语化：内部叫「掌握度」「薄弱知识点」，界面上一律说人话。
 */
@Composable
fun HomeScreen(
    onOpenMistakes: () -> Unit,
    onOpenReviewMaterial: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenKnowledgePoint: (String) -> Unit = {},
    onOpenCompanion: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier =
            modifier.fillMaxSize().background(Tokens.Background)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Tokens.SpaceLg),
    ) {
        Spacer(Modifier.height(Tokens.SpaceLg))

        Text(
            text = state.greeting,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = Tokens.OnSurface,
        )

        // 日期与复习进度只在数据就绪后出现：加载中显示 0 题会像「今天没任务」。
        if (!state.loading) {
            Spacer(Modifier.height(Tokens.SpaceXs))
            TodayStatusRow(dueCount = state.dueReviewCount, progress = state.todayProgress)
        }

        state.error?.let { message ->
            Spacer(Modifier.height(Tokens.SpaceSm))
            ErrorBanner(message = message)
        }

        if (state.loading) {
            Spacer(Modifier.height(Tokens.SpaceLg))
            SkeletonList(rows = 6)
        } else {
            HomeSections(
                state = state,
                onOpenMistakes = onOpenMistakes,
                onOpenReviewMaterial = onOpenReviewMaterial,
                onOpenHub = onOpenHub,
                onOpenKnowledgePoint = onOpenKnowledgePoint,
                onOpenCompanion = onOpenCompanion,
            )
        }

        Spacer(Modifier.height(Tokens.SpaceXl))
    }
}

/** 三块内容，顺序即优先级：先看哪块最弱，再看最近学得怎么样，最后才是去别处。 */
@Composable
private fun HomeSections(
    state: HomeUiState,
    onOpenMistakes: () -> Unit,
    onOpenReviewMaterial: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenKnowledgePoint: (String) -> Unit,
    onOpenCompanion: () -> Unit,
) {
    val forgotten = state.forgottenKpoints
    val weak = state.weakKpoints

    Spacer(Modifier.height(18.dp))
    SectionTitle(title = "最近不熟的知识点")
    Spacer(Modifier.height(Tokens.SpaceSm))
    if (forgotten.isEmpty() && weak.isEmpty()) {
        EmptyGuideCard(
            text = "还没有记录。拍一道不会的题，或在错题本里标一道，这里就会把最不熟的知识点排出来。",
            actionLabel = "去错题本看看",
            onAction = onOpenMistakes,
        )
    } else {
        // 常问组用问号锚点、常错组用科目首字锚点：两组成因不同，先靠形状分开再看内容。
        forgotten.forEach { item ->
            WeakKpointRow(
                name = item.name,
                subtitle = "写作业时问过 " + item.askCount + " 次",
                onClick = { onOpenKnowledgePoint(item.kpointId) },
                leading = { ForgottenBadge() },
            )
            Spacer(Modifier.height(Tokens.SpaceSm))
        }
        weak.forEach { item ->
            WeakKpointRow(
                name = item.name,
                subtitle = item.subjectLabel + " · 错过 " + item.mistakeCount + " 次",
                onClick = { onOpenKnowledgePoint(item.id) },
                leading = { SubjectBadge(subject = item.subjectLabel) },
            )
            Spacer(Modifier.height(Tokens.SpaceSm))
        }
    }

    Spacer(Modifier.height(18.dp))
    SectionTitle(title = "近期学情")
    Spacer(Modifier.height(Tokens.SpaceSm))
    // 指标块永远有四个（数值为 0 也照常显示）：
    // 空态交给下面那句提示，而不是把整块藏起来——藏起来更像「坏了」。
    state.metrics.chunked(2).forEach { rowMetrics ->
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            rowMetrics.forEach { metric ->
                MetricCard(metric = metric, modifier = Modifier.weight(1f))
            }
            repeat(2 - rowMetrics.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (state.overviewHint.isNotBlank()) {
        Text(
            text = state.overviewHint,
            style = MaterialTheme.typography.bodySmall,
            color = Tokens.OnSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }

    Spacer(Modifier.height(18.dp))
    SectionTitle(title = "常用功能")
    Spacer(Modifier.height(Tokens.SpaceSm))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QuickEntry(
            title = "陪伴作业",
            subtitle = "写作业时用：每题先自己想五分钟",
            icon = Icons.Filled.Timer,
            onClick = onOpenCompanion,
            modifier = Modifier.weight(1f),
        )
        QuickEntry(
            title = "错题本",
            subtitle = "不会、做错、存疑的都在这",
            icon = Icons.AutoMirrored.Filled.MenuBook,
            onClick = onOpenMistakes,
            modifier = Modifier.weight(1f),
        )
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QuickEntry(
            title = "复习资料",
            subtitle = "考试前打印一份",
            icon = Icons.Filled.PictureAsPdf,
            onClick = onOpenReviewMaterial,
            modifier = Modifier.weight(1f),
        )
        QuickEntry(
            title = "全部功能",
            subtitle = "知识点、学情、设置",
            icon = Icons.Filled.Apps,
            onClick = onOpenHub,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = Tokens.OnSurface,
    )
}

/**
 * 问候语下的一行：当天日期 + 今日复习进度环 + 一句状态。
 *
 * 进度环很小，只承担「今天做没做」的扫视判断；
 * 具体数字交给下面的学情卡，这里不重复。
 */
@Composable
private fun TodayStatusRow(
    dueCount: Int,
    progress: Float,
) {
    val done = dueCount == 0 || progress >= 1f
    val accent = if (done) Tokens.Success else Tokens.Primary
    val today = remember { LocalDate.now() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = today.monthValue.toString() + "月" + today.dayOfMonth + "日 · " + chineseWeekday(today.dayOfWeek),
            style = MaterialTheme.typography.bodySmall,
            color = Tokens.OnSurfaceVariant,
        )
        Spacer(Modifier.width(Tokens.SpaceMd))
        CircularProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.size(16.dp),
            strokeWidth = 3.dp,
            color = accent,
            trackColor = Tokens.Outline,
            strokeCap = StrokeCap.Round,
        )
        Spacer(Modifier.width(Tokens.SpaceXs))
        Text(
            text = if (done) "今日复习已完成" else "还有 " + dueCount + " 题待复习",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = accent,
        )
    }
}

private fun chineseWeekday(day: DayOfWeek): String =
    when (day) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

/** 数据查询失败时的横幅：宁可让学生看到原因，也不留一个安静的错误页面。 */
@Composable
private fun ErrorBanner(message: String) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .background(Tokens.ErrorContainer, RoundedCornerShape(Tokens.RadiusMedium))
                .padding(horizontal = Tokens.SpaceMd, vertical = Tokens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.ReportProblem,
            contentDescription = null,
            tint = Tokens.Error,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(Tokens.SpaceSm))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = Tokens.Error,
        )
    }
}

/**
 * 单个概览指标卡：图标圆标 + 数字 + 标签 + 一句说明（可选进度条）。
 *
 * 图标按指标语义区分（复习用闹钟、错题用本子、多练用警示、已掌握用对勾），
 * 数字再按语义配色：扫视时先靠形状与颜色分轻重，四张卡不再是同一个紫。
 */
@Composable
private fun MetricCard(
    metric: HomeMetric,
    modifier: Modifier = Modifier,
) {
    val palette = metricPaletteOf(metric.key)
    SurfaceCard(modifier = modifier, tone = CardTone.Tint) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier.size(Tokens.IconBoxSmall)
                        .background(palette.container, RoundedCornerShape(Tokens.RadiusIcon)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = metricIconOf(metric.key),
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.width(Tokens.SpaceSm))
            Text(
                text = metric.label,
                style = MaterialTheme.typography.labelMedium,
                color = Tokens.OnSurfaceVariant,
            )
        }
        Spacer(Modifier.height(Tokens.SpaceSm))
        Text(
            text = metric.value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.accent,
        )
        if (metric.caption.isNotBlank()) {
            Text(
                text = metric.caption,
                style = MaterialTheme.typography.labelSmall,
                color = Tokens.OnSurfaceVariant,
            )
        }
        // 进度条只在有明确完成度时出现（目前只有「今天待复习」）
        metric.progress?.let { value ->
            Spacer(Modifier.height(Tokens.SpaceSm))
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Tokens.Outline, RoundedCornerShape(2.dp)),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth(value.coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(
                                if (value >= 1f) Tokens.Success else palette.accent,
                                RoundedCornerShape(2.dp),
                            ),
                )
            }
        }
    }
}

/** 指标的语义配色：accent 用于数字与图标，container 用于图标底。 */
private data class MetricPalette(
    val accent: Color,
    val container: Color,
)

/**
 * 指标 key -> 语义配色。待复习是「今天要做的事」用主色；
 * 错题与薄弱是警示信息，用暖色；已掌握是正面结果，用绿色。
 * 未定义的 key 退回主色。
 */
private fun metricPaletteOf(key: String): MetricPalette =
    when (key) {
        "week" -> MetricPalette(Tokens.Warning, Tokens.WarningContainer)
        "weak" -> MetricPalette(Tokens.MasteryLow, Tokens.ErrorContainer)
        "mastered" -> MetricPalette(Tokens.Success, Tokens.SuccessContainer)
        else -> MetricPalette(Tokens.Primary, Tokens.PrimaryContainer)
    }

/** 指标 key -> 图标。未定义的 key 退回通用图标。 */
private fun metricIconOf(key: String): androidx.compose.ui.graphics.vector.ImageVector =
    when (key) {
        "due" -> Icons.Filled.NotificationsActive
        "week" -> Icons.AutoMirrored.Filled.EventNote
        "weak" -> Icons.Filled.ReportProblem
        "mastered" -> Icons.Filled.CheckCircle
        else -> Icons.Filled.Book
    }

/**
 * 快捷入口卡：图标 + 标题 + 说明。
 *
 * 每个入口都配图标而不是只有文字：首页原来的四张卡全是纯文字块，
 * 眼睛扫过去分不清哪张是哪张，加了图标之后可以按形状找。
 */
@Composable
private fun QuickEntry(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SurfaceCard(modifier = modifier, onClick = onClick) {
        Box(
            modifier =
                Modifier.size(Tokens.IconBoxSmall)
                    .background(Tokens.PrimaryContainer, RoundedCornerShape(Tokens.RadiusIcon)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Tokens.Primary,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.height(Tokens.SpaceSm))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
            color = Tokens.OnSurface,
        )
        Spacer(Modifier.height(2.dp))
        Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = Tokens.OnSurfaceVariant)
    }
}

/**
 * 「最近不熟的知识点」列表行：锚点 + 名称 + 一行说明。
 *
 * 副标题由调用方拼好传入：常问组说「问过几次」，常错组说「错过几次」，
 * 两种口径不能共用同一句模板，否则会把问过的次数错标成错过。
 */
@Composable
private fun WeakKpointRow(
    name: String,
    subtitle: String,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    SurfaceCard(modifier = Modifier.fillMaxWidth(), tone = CardTone.Tint, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading()
            Spacer(Modifier.width(Tokens.SpaceSm))
            Column(Modifier.weight(1f)) {
                Text(text = name, style = MaterialTheme.typography.bodyLarge, color = Tokens.OnSurface)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Tokens.OnSurfaceVariant,
                )
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = Tokens.OutlineStrong)
        }
    }
}

/** 常问组锚点：问号图标，表达「想不起来」。 */
@Composable
private fun ForgottenBadge() {
    Box(
        modifier =
            Modifier.size(Tokens.IconBoxSmall)
                .background(Tokens.WarningContainer, RoundedCornerShape(Tokens.RadiusIcon)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.HelpOutline,
            contentDescription = null,
            tint = Tokens.Warning,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** 常错组锚点：科目首字，扫视时先按科目归类。 */
@Composable
private fun SubjectBadge(subject: String) {
    Box(
        modifier =
            Modifier.size(Tokens.IconBoxSmall)
                .background(Tokens.PrimaryContainer, RoundedCornerShape(Tokens.RadiusIcon)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = subject.take(1),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = Tokens.OnPrimaryContainer,
        )
    }
}

/**
 * 空态引导卡：图标 + 一句话 + 一个明确出路。
 *
 * 空态不是「坏了」的证据，是新用户的第一次指路：与其一行灰字，
 * 不如直接给出下一步可点的地方。
 */
@Composable
private fun EmptyGuideCard(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    SurfaceCard(modifier = Modifier.fillMaxWidth(), tone = CardTone.Tint) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier.size(Tokens.IconBoxLarge)
                        .background(Tokens.Surface, RoundedCornerShape(Tokens.RadiusIcon)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Lightbulb,
                    contentDescription = null,
                    tint = Tokens.Warning,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(Tokens.SpaceMd))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.OnSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
