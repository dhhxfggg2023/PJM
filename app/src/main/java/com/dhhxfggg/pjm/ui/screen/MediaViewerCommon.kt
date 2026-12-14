package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PlayerProgressState
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.formatPlaybackTime
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import java.io.File

// 各查看器共用的小部件与无状态工具。
//
// 顶栏与兜底页只保留一份实现：所有查看器都要用它们，
// 各写一份时返回按钮的位置与配色会逐屏漂移。

/** 播放/暂停按钮：只读 isPlaying（低频变化），不牵动整屏 */
@Composable
internal fun AudioPlayPauseButton(
    progress: PlayerProgressState,
    controller: MediaController?,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = { if (progress.isPlaying) controller?.pause() else controller?.play() },
            modifier = Modifier.size(64.dp),
        ) {
            Icon(
                imageVector = if (progress.isPlaying) Lucide.Pause else Lucide.Play,
                contentDescription = stringResource(if (progress.isPlaying) R.string.action_pause else R.string.action_play),
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

/** 拖动进度时中间的「当前 / 总长」提示（控制栏不可见时才出现） */
@Composable
internal fun VideoScrubHint(
    progress: PlayerProgressState,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible || !progress.scrubbing) return
    Box(
        modifier =
            modifier
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                .padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Compact),
    ) {
        Text(
            text = formatPlaybackTime(progress.shownPositionMs) + " / " + formatPlaybackTime(progress.durationMs),
            color = Color.White,
        )
    }
}

/**
 * 歌词面板：当前行高亮 + 自动滚动 + 点一句跳过去。
 *
 * 单独成 composable，是为了把「每 500ms 变的 progress」的读取关在这一层；
 * 当前行下标用 derivedStateOf 缓存，item 内只做一次下标比较（不再是每项一遍 indexOfLast）。
 */
@Composable
internal fun LyricsList(
    lyrics: List<Pair<Long, String>>,
    progress: PlayerProgressState,
    onSeekTo: (Long) -> Unit,
) {
    val listState =
        androidx.compose.foundation.lazy
            .rememberLazyListState()
    val activeIndex by remember(lyrics) {
        derivedStateOf { lyrics.indexOfLast { it.first <= progress.positionMs } }
    }
    // 稳定 key：时间戳 + 文字（重复行由 uniqueKeys 补序号，避免 LazyColumn 因 key 重复崩溃）
    val lyricKeys = remember(lyrics) { uniqueKeys(lyrics.map { it.first.toString() + "|" + it.second }) }
    LaunchedEffect(activeIndex) {
        if (activeIndex > 0) {
            runCatching { listState.animateScrollToItem(activeIndex) }
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).padding(bottom = 24.dp),
    ) {
        items(lyrics.size, key = { lyricKeys[it] }) { index ->
            val (startMs, text) = lyrics[index]
            val active = index == activeIndex
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onSeekTo(startMs) }
                        .padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Small),
            )
        }
    }
}

// ---------------- 兜底 ----------------

@Composable
internal fun UnsupportedViewer(
    file: File,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.error_unsupported_preview), color = Color.White)
            Spacer(Modifier.height(PjmSpacing.Roomy))
            // 兜底页唯一的出路，就是这一页的主操作，走主操作档。
            PrimaryActionButton(
                text = stringResource(R.string.action_open_with_system),
                onClick = { FileUtils.openFileWithSystemApp(context, file) },
            )
        }
        ViewerTopBar(title = "", onBack = onBack, modifier = Modifier.align(Alignment.TopCenter))
    }
}

// ---------------- 公共组件 ----------------

@Composable
internal fun ViewerTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .statusBarsPadding()
                .padding(horizontal = PjmSpacing.Tight, vertical = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 返回是通用图标，不再加小字。
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // 顶栏压在黑色半透明浮层上，必须显式给白色：默认的 onSurfaceVariant 会糊进背景。
            PjmIconButton(
                icon = Lucide.ArrowLeft,
                contentDescription = stringResource(R.string.action_back),
                onClick = onBack,
                tint = Color.White,
            )
        }
        Text(
            text = title,
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
