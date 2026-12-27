package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.ChainProgress
import com.dhhxfggg.pjm.domain.util.OperationTask
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage

/**
 * 主界面顶部全局进度区：进行中的操作共享一条分色进度条，无任务时改挂版本更新横幅。
 *
 * 同一条链路的多个动作共用一个 taskId，阶段边界写在 [OperationTask.stages] 上；
 * 多个并行任务则各占一段，任务内部仍保留自己的动作分段。
 */
@Composable
internal fun BoxScope.GlobalProgressHost(tasks: List<OperationTask>) {
    val current = tasks.firstOrNull()
    var shown by remember { mutableStateOf<List<OperationTask>>(emptyList()) }
    var visible by remember { mutableStateOf(false) }
    // 以整个列表为 key：首任务已完成后，其余并行任务或阶段文案继续变化时也要刷新
    LaunchedEffect(tasks) {
        if (current != null) {
            shown = tasks
            visible = true
        } else {
            visible = false
        }
    }
    val shownTasks =
        shown
            .filter { it.isActive || it.progress < 1f || it.isError }
            .distinctBy { it.taskId }
    val aggregate = remember(shownTasks) { aggregateProgress(shownTasks) }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.TopCenter),
        enter =
            fadeIn(tween(PROGRESS_ENTER_MS)) +
                slideInVertically(tween(PROGRESS_ENTER_MS)) { -it / 2 },
        exit = fadeOut(tween(PROGRESS_EXIT_MS)),
    ) {
        if (shownTasks.isNotEmpty()) {
            val activeIndex =
                shownTasks.indexOfFirst { it.progress < 1f && !it.isError }.let {
                    if (it < 0) shownTasks.lastIndex else it
                }
            GlobalProgressOverlay(
                progress = aggregate.progress,
                message = aggregate.message,
                isIndeterminate = aggregate.isIndeterminate,
                stages = aggregate.stages,
                segmentProgress = aggregate.segmentProgress,
                activeSegmentIndex = aggregate.activeSegmentIndex,
                onCancel = {
                    shownTasks.getOrNull(activeIndex)?.taskId?.let {
                        CabinetManager.requestCancelTask(it)
                    }
                },
            )
        }
    }
    UpdateNoticeBanner(
        modifier = Modifier.align(Alignment.TopCenter),
        suppressed = current != null,
    )
}

private const val PROGRESS_ENTER_MS = 220
private const val PROGRESS_EXIT_MS = 220

/** 多任务聚合后的进度状态：一条进度条、多段不同颜色。 */
internal data class AggregateProgress(
    val progress: Float,
    val message: String,
    val isIndeterminate: Boolean,
    val stages: List<Float>,
    val segmentProgress: List<Float>,
    val activeSegmentIndex: Int = -1,
)

/**
 * 共享进度条的聚合规则：一条进度条、多段不同颜色。
 *
 * - 单个任务带 [OperationTask.stages]（同一条链路的多个动作，如查重、导入、打包）：
 *   保留它自己的阶段边界，每个动作一段独立颜色；已完成动作整段填满，当前动作只填自己那一段，
 *   总进度就是任务进度，最后一个动作未完成前不会到 100%。
 * - 多个任务并行：每个任务先按任务数均分总长度，任务内部若有阶段再按阶段边界细分，
 *   所以单任务与多任务走同一套分段逻辑，不会把链路阶段退化成单色。
 * - 全部任务/动作完成才到 100%。
 */
internal fun aggregateProgress(tasks: List<OperationTask>): AggregateProgress {
    if (tasks.isEmpty()) return AggregateProgress(0f, "", false, emptyList(), emptyList())
    val count = tasks.size
    val bounds = mutableListOf<Float>()
    val fills = mutableListOf<Float>()
    val taskStartIndex = IntArray(count)
    var total = 0f
    tasks.forEachIndexed { index, task ->
        val taskSpan = 1f / count
        val taskStart = taskSpan * index
        val taskEnd = if (index == count - 1) 1f else taskSpan * (index + 1)
        val local = if (task.isError) 1f else task.progress.coerceIn(0f, 1f)
        total += taskSpan * local
        taskStartIndex[index] = bounds.size
        val own = if (task.stages.size >= 2) ChainProgress.normalize(task.stages) else listOf(1f)
        own.forEachIndexed { i, boundary ->
            // 任务内按自身阶段边界细分；最后一段的绝对边界钉在 taskEnd，避免浮点误差产生零宽段
            val absolute =
                if (i == own.lastIndex) taskEnd else (taskStart + taskSpan * boundary).coerceIn(taskStart, taskEnd)
            bounds.add(absolute)
            val segmentStart = if (i == 0) 0f else own[i - 1]
            fills.add(((local - segmentStart) / (boundary - segmentStart)).coerceIn(0f, 1f))
        }
    }
    val activeTaskIndex = tasks.indexOfFirst { it.progress < 1f && !it.isError }.let { if (it < 0) count - 1 else it }
    val active = tasks[activeTaskIndex]
    val done = tasks.count { it.progress >= 1f || it.isError }
    val message =
        if (count > 1) {
            if (done >= count) active.message else active.message + "（" + done + "/" + count + "）"
        } else {
            active.message
        }
    val activeSegmentIndex =
        if (tasks[activeTaskIndex].progress >= 1f && !tasks[activeTaskIndex].isError) {
            bounds.lastIndex
        } else {
            val base = taskStartIndex[activeTaskIndex]
            val ownCount = bounds.size - base
            (base until base + ownCount).firstOrNull { fills[it] < 1f } ?: (base + ownCount - 1)
        }
    return AggregateProgress(
        progress = total.coerceIn(0f, 1f),
        message = message,
        isIndeterminate = tasks.any { it.isIndeterminate } && total < 1f,
        stages = bounds,
        segmentProgress = fills,
        activeSegmentIndex = activeSegmentIndex,
    )
}

@Composable
internal fun GlobalProgressOverlay(
    progress: Float,
    message: String,
    isIndeterminate: Boolean = false,
    stages: List<Float> = emptyList(),
    segmentProgress: List<Float> = emptyList(),
    activeSegmentIndex: Int = -1,
    onCancel: (() -> Unit)? = null,
) {
    val animatedProgress by animateFloatAsState(targetValue = progress, label = "SmoothProg")
    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro)
                .statusBarsPadding(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.98f)),
        elevation = CardDefaults.cardElevation(8.dp),
    ) {
        Column(Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Compact)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isIndeterminate) {
                    PjmCircularProgress(size = 22.dp, strokeWidth = PjmStroke.Ring)
                } else {
                    PjmCircularProgress(progress = animatedProgress, size = 22.dp, strokeWidth = PjmStroke.Ring)
                }
                Spacer(Modifier.width(PjmSpacing.Normal))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(PjmSpacing.Small))
                if (!isIndeterminate) {
                    Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                if (onCancel != null) {
                    Spacer(Modifier.width(PjmSpacing.Hair))
                    PjmIconButton(
                        icon = Lucide.X,
                        contentDescription = stringResource(R.string.content_desc_cancel_task),
                        onClick = onCancel,
                        iconSize = PjmIconSize.Text,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            when {
                isIndeterminate -> PjmLinearProgress(modifier = Modifier.fillMaxWidth())
                stages.size >= 2 ->
                    StagedProgressBar(
                        progress = animatedProgress,
                        stages = stages,
                        segmentProgress = segmentProgress,
                        activeSegmentIndex = activeSegmentIndex,
                    )
                else -> PjmLinearProgress(progress = animatedProgress, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** 分阶段/多操作彩色进度条：每段按自身完成比例填充，颜色区分不同操作。 */
@Composable
internal fun StagedProgressBar(
    progress: Float,
    stages: List<Float>,
    segmentProgress: List<Float> = emptyList(),
    activeSegmentIndex: Int = -1,
    modifier: Modifier = Modifier,
) {
    val colors = progressPalette
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(PjmSpacing.Tight)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)),
    ) {
        Row(Modifier.fillMaxSize()) {
            stages.forEachIndexed { index, boundary ->
                val start = if (index == 0) 0f else stages[index - 1]
                val end = boundary.coerceIn(start, 1f)
                val span = end - start
                if (span > 0f) {
                    Box(Modifier.weight(span).fillMaxHeight()) {
                        val color = colors[index % colors.size]
                        val trackAlpha = if (index == activeSegmentIndex) 0.38f else 0.18f
                        Box(Modifier.fillMaxSize().background(color.copy(alpha = trackAlpha)))
                        val filled =
                            if (segmentProgress.size == stages.size) {
                                segmentProgress[index].coerceIn(0f, 1f)
                            } else {
                                ((progress - start) / span).coerceIn(0f, 1f)
                            }
                        if (filled > 0f) {
                            Box(
                                Modifier
                                    .fillMaxWidth(filled)
                                    .fillMaxHeight()
                                    .background(color),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 共享进度条配色：色相彼此拉开，相邻操作一眼能区分；超过 7 个时循环使用。 */
private val progressPalette: List<Color> =
    listOf(
        PresetDustyBlue,
        PresetAmber,
        PresetRose,
        PresetSage,
        PresetLavender,
        PresetBiliPink,
        PresetForest,
    )
