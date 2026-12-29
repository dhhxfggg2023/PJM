package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.UpdateController
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import kotlinx.coroutines.delay

/**
 * 横幅进/出场时长。
 *
 * 与提示条（`PjmNoticeHost` 的 220ms）和进度卡共用同一档 ——
 * 这三者都挂在顶部同一块位置，时长不一致时一次任务结束会看到
 * 「横幅先出现、进度卡还没淡完」的叠影。
 */
private const val BANNER_ANIM_MS = 220

/**
 * 顶部「版本更新」提示横幅。
 *
 * 行为：
 *  - App 启动后延迟数秒静默检查 GitHub 最新 Release（失败/无更新不打扰）；
 *  - 发现新版本 → 从屏幕最上方滑入横幅，约 8 秒后自动淡出，也可点 × 立即关闭；
 *  - 点击横幅 → 应用内直接下载安装（带进度）；完成后自动拉起系统安装器；
 *  - 下载失败给出 Toast 提示。
 *
 * 检查与下载的协程都放在 [UpdateController]（进程级作用域），本组件只做观察者：
 * 它在 MainActivity 中是条件组合的（`if (opTasks.isEmpty())`），旋转屏幕或任何后台
 * 任务出现都会让它离开组合，协程若挂在这里会被静默取消，用户看不到任何提示。
 *
 * 用法：放在全局最外层 Box 中即可（建议靠后声明以覆盖在内容层之上）。
 *
 * @param suppressed 为 true 时强制隐藏（例如有任务进度卡占了同一块位置）。
 *   用参数而不是由调用方条件组合：调用方一旦 `if (...) UpdateNoticeBanner()`，
 *   横幅会随条件直接增删组合，它自己的淡入淡出就永远播不完。
 */
@Composable
fun UpdateNoticeBanner(
    modifier: Modifier = Modifier,
    suppressed: Boolean = false,
) {
    val context = LocalContext.current
    val update by UpdateController.available.collectAsStateWithLifecycle()
    val downloadProgress by UpdateController.downloadProgress.collectAsStateWithLifecycle()
    val dismissed by UpdateController.dismissed.collectAsStateWithLifecycle()
    val message by UpdateController.message.collectAsStateWithLifecycle()

    // 启动后静默检查一次（controller 内部幂等，重组不会重复触发）
    LaunchedEffect(Unit) {
        UpdateController.checkOnce(context)
    }

    // 一次性提示：下载失败或安装回退。消息保持为可延迟本地化的 UiText，在组合期按当前语言解析。
    val messageText = message?.asString()
    LaunchedEffect(messageText) {
        val text = messageText ?: return@LaunchedEffect
        AppNoticeBus.warning(title = text)
        UpdateController.consumeMessage()
    }

    // 点横幅先看「更新了什么」，再决定装还是跳过 —— 不再一点就下载。
    var showDetails by remember { mutableStateOf(false) }

    // 出现约 8 秒后淡出；下载中不消失，避免用户错过进度。
    // 用户正在读更新说明时也不能消失：那一刻横幅被清掉会连带把弹窗关掉。
    LaunchedEffect(update, downloadProgress, showDetails) {
        if (update != null && downloadProgress == null && !dismissed && !showDetails) {
            delay(8000)
            UpdateController.dismiss()
        }
    }

    if (showDetails) {
        val current = update
        if (current == null) {
            showDetails = false
        } else {
            UpdateAvailableDialog(
                update = current,
                onSkip = {
                    showDetails = false
                    UpdateController.skipThisVersion(context)
                },
                onDownload = {
                    showDetails = false
                    UpdateController.startDownload(context)
                },
                // 点遮罩/返回只关窗口：不算跳过，下次启动仍会提示这一版
                onDismissRequest = { showDetails = false },
            )
        }
    }

    // 横幅本身的显示条件：有更新、没被关掉、没被宿主页面压住
    val show = update != null && !dismissed && !suppressed
    val progress = downloadProgress

    AnimatedVisibility(
        visible = show,
        // 时长显式给：默认的 `tween()` 是 300ms 且用线性缓动，
        // 横幅从顶部整条滑下来时收尾会显得「一顿」。
        enter =
            slideInVertically(tween(BANNER_ANIM_MS, easing = FastOutSlowInEasing)) { -it } +
                fadeIn(tween(BANNER_ANIM_MS)),
        exit =
            slideOutVertically(tween(BANNER_ANIM_MS, easing = FastOutSlowInEasing)) { -it } +
                fadeOut(tween(BANNER_ANIM_MS)),
        modifier = modifier,
    ) {
        val current = update ?: return@AnimatedVisibility

        Card(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair)
                    .statusBarsPadding()
                    .clickable(enabled = progress == null) { showDetails = true },
            colors =
                CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.98f),
                ),
            elevation = CardDefaults.cardElevation(8.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Compact),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (progress != null) {
                    PjmCircularProgress(size = 20.dp, strokeWidth = PjmStroke.Ring)
                } else {
                    Icon(
                        imageVector = Lucide.Download,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(PjmSpacing.Normal))
                val text =
                    if (progress != null) {
                        stringResource(R.string.update_banner_downloading, (progress * 100).toInt())
                    } else {
                        stringResource(R.string.update_banner_text, current.latestVersion)
                    }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.width(PjmSpacing.Hair))
                if (progress != null) {
                    PjmIconButton(
                        icon = Lucide.X,
                        contentDescription = stringResource(R.string.action_cancel_download),
                        onClick = { UpdateController.cancelDownload() },
                        iconSize = PjmIconSize.Text,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                // 关闭按钮的命中区补到 48dp：图标本身只有 16dp，
                // 直接用它当触控目标在单手持机时很难点中；视觉尺寸保持 16dp 不变。
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    // 走统一图标按钮：压在主色容器上，tint 必须显式给
                    // （默认的中性色在 onPrimaryContainer 底上对比度不足）
                    PjmIconButton(
                        icon = Lucide.X,
                        contentDescription = stringResource(R.string.update_banner_close),
                        onClick = { UpdateController.dismissByUser(context) },
                        iconSize = PjmIconSize.Text,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (progress != null) {
                PjmLinearProgress(progress = progress, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(PjmSpacing.Hair))
            }
        }
    }
}
