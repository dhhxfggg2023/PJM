package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.delay

/**
 * 提示条进/出场时长，与进度卡、更新横幅统一。
 *
 * 注意 [PjmNoticeHost] 里等退场播完的 `delay(220)` 必须和这里保持一致：
 * 那个 delay 是「等动画播完再清状态」，改一个不改另一个就会看到提示条闪断。
 */
private const val NOTICE_ANIM_MS = 220

/**
 * 应用内提示条（自绘，替代系统 Toast 与系统通知）。
 *
 * 为什么不用系统的：
 * · 系统 Toast 与系统通知的字体、圆角、配色都不受应用主题控制，
 *   在一套玻璃拟态（PjmAeroDialog / AppTheme）里显得格格不入；
 * · 系统通知还会留在通知栏，而这类一次性提示（「已用保存的密码解开」）没有回顾价值。
 *
 * 视觉与进度条一脉相承：顶端悬浮、圆角、半透明背景、圆点图标 + 两行文本。
 */
enum class PjmNoticeTone { Info, Success, Warning }

data class PjmNotice(
    val id: Long = System.nanoTime(),
    val title: String,
    val detail: String? = null,
    val tone: PjmNoticeTone = PjmNoticeTone.Info,
    val icon: ImageVector? = null,
    /** 停留时长；0 表示需要用户手动关闭。默认值由 [AppNoticeBus.NORMAL_DURATION_MS] 统一给出 */
    val durationMs: Long = AppNoticeBus.NORMAL_DURATION_MS,
)

/**
 * 提示条宿主：挂在页面根部，一次显示一条，新的覆盖旧的。
 *
 * 用覆盖层而不是 Snackbar：Snackbar 会挤压底部导航，而这个应用底部是常驻页签。
 */
@Composable
fun PjmNoticeHost(
    notice: PjmNotice?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var visible by remember { mutableStateOf(false) }

    // 记住最后一条提示（#176）：
    // 若把 visible=false 与 `if (notice != null)` 放在同一帧生效，
    // 卡片会被直接移除，exitTransition 永无机会播放（提示条瞬间消失）。
    // 所以：visible 单独控制显隐，内容用 remember 保留最后一条，
    // 于是退场动画能真正播完。
    var lastNotice by remember { mutableStateOf<PjmNotice?>(null) }
    LaunchedEffect(notice?.id) {
        if (notice == null) {
            visible = false
            return@LaunchedEffect
        }
        lastNotice = notice
        visible = true
        if (notice.durationMs > 0) {
            delay(notice.durationMs)
            visible = false
            // 等退场动画播完再清状态，否则会看到提示条瞬间消失
            delay(220)
            onDismiss()
        }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = visible,
            // 与进度卡、更新横幅统一用 220ms + FastOutSlowIn：
            // 三者都挂在屏幕顶部同一块位置，时长不一致时会出现
            // 「一个还没淡完、另一个已经出现」的叠影。
            enter =
                fadeIn(tween(NOTICE_ANIM_MS)) +
                    slideInVertically(tween(NOTICE_ANIM_MS, easing = FastOutSlowInEasing)) { -it },
            exit =
                fadeOut(tween(NOTICE_ANIM_MS)) +
                    slideOutVertically(tween(NOTICE_ANIM_MS, easing = FastOutSlowInEasing)) { -it },
        ) {
            lastNotice?.let { PjmNoticeCard(notice = it, onDismiss = onDismiss) }
        }
    }
}

@Composable
private fun PjmNoticeCard(
    notice: PjmNotice,
    onDismiss: () -> Unit,
) {
    val accent =
        when (notice.tone) {
            PjmNoticeTone.Info -> MaterialTheme.colorScheme.primary
            PjmNoticeTone.Success -> Color(0xFF4CD07D)
            PjmNoticeTone.Warning -> Color(0xFFFFB020)
        }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Normal),
        shape = RoundedCornerShape(18.dp),
        // 必须不透明：提示条悬在内容之上，半透明会让底下的标题透出来，
        // 看起来像两层字叠在一起。
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 10.dp,
        onClick = onDismiss,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Roomy),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            Box(
                modifier =
                    Modifier
                        .width(PjmSpacing.Hair)
                        .background(accent, AppShapes.hairline)
                        .padding(vertical = PjmSpacing.Roomy),
            )
            Spacer(Modifier.width(PjmSpacing.Normal))
            // liveRegion（#177）：读屏用户感知不到「本次用保存的密码解开」这类关键提示。
            // polite 让读屏在提示出现时插播一段。
            Column(
                Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    notice.icon?.let {
                        Icon(it, contentDescription = null, tint = accent)
                        Spacer(Modifier.width(PjmSpacing.Small))
                    }
                    Text(
                        text = notice.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                notice.detail?.let {
                    Spacer(Modifier.width(PjmSpacing.Micro))
                    Text(
                        text = it,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
