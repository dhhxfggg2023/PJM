package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.ChatAttachment
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.FileThumbnail
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.chatSp
import com.dhhxfggg.pjm.ui.viewmodel.AttachmentUi
import java.util.Locale

/**
 * 一条消息里的附件。
 *
 * ### 为什么不是「缩略图 + 文件名」一行了事
 * 这些附件是用户**发过来想看得见、听得见**的东西。只画一张静态小图时：
 * 视频不知道多长、音频点了没反应、PDF 点不开 —— 用户会以为发失败了。
 * 所以每一类都按它真实的样子画，并且**点得开**：
 *  - 图片：整个缩略图可点 → 全屏可缩放查看；
 *  - 视频：封面 + 时长 + 播放键 → 全屏播放器；
 *  - 音频：气泡内直接播（进度可拖），右侧另有「进播放器」的入口；
 *  - 文件：类型图标 + 名字 + 大小 → 对应的查看器（PDF/压缩包/文本/APK…）。
 *
 * ### 为什么文件失效要单独画
 * 库里的文件可能被删、私有目录可能被清缓存。画成一张正常的卡但点不开，
 * 用户只会觉得界面坏了；写明「已失效」至少解释了发生什么。
 */
@Composable
internal fun MessageAttachments(
    attachments: List<AttachmentUi>,
    audio: ChatAudioController,
    iconPack: IconPack,
    onOpen: (AttachmentUi) -> Unit,
    onOpenPlayer: (AttachmentUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth().padding(PjmSpacing.Small),
        verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
    ) {
        attachments.forEach { item ->
            when (item.kind) {
                ChatAttachment.Kind.Image -> ImageAttachment(item = item, onOpen = onOpen)
                ChatAttachment.Kind.Video -> VideoAttachment(item = item, iconPack = iconPack, onOpen = onOpen)
                ChatAttachment.Kind.Audio ->
                    AudioAttachment(
                        item = item,
                        audio = audio,
                        iconPack = iconPack,
                        onOpenPlayer = onOpenPlayer,
                    )
                ChatAttachment.Kind.File -> FileAttachment(item = item, iconPack = iconPack, onOpen = onOpen)
            }
        }
    }
}

/** 图片：铺满气泡宽度、限高，整块可点 */
@Composable
private fun ImageAttachment(
    item: AttachmentUi,
    onOpen: (AttachmentUi) -> Unit,
) {
    if (item.missing) {
        MissingAttachment(item = item)
        return
    }
    val modifier =
        Modifier
            .fillMaxWidth()
            .height(INLINE_IMAGE_HEIGHT)
            .clip(AppShapes.inner)
            .clickable { onOpen(item) }
    // 库内图走统一的缩略图管线（视频帧、内存缓存键都在里面）；
    // 本地图直接用 File 交给 Coil 采样解码 —— 不自己读字节，避免大图 OOM。
    val local = item.localFile
    if (item.cabinetFile != null) {
        FileThumbnail(
            fileEntity = item.cabinetFile,
            size = THUMB_PX,
            crossfade = true,
            modifier = modifier,
        )
    } else if (local != null) {
        AsyncImage(
            model = local,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

/** 视频：封面 + 播放键 + 时长角标 */
@Composable
private fun VideoAttachment(
    item: AttachmentUi,
    iconPack: IconPack,
    onOpen: (AttachmentUi) -> Unit,
) {
    if (item.missing) {
        MissingAttachment(item = item)
        return
    }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(INLINE_VIDEO_HEIGHT)
                .clip(AppShapes.inner)
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable { onOpen(item) },
        contentAlignment = Alignment.Center,
    ) {
        val local = item.localFile
        if (item.cabinetFile != null) {
            FileThumbnail(
                fileEntity = item.cabinetFile,
                size = THUMB_PX,
                crossfade = true,
                modifier = Modifier.fillMaxWidth().height(INLINE_VIDEO_HEIGHT),
            )
        } else if (local != null) {
            AsyncImage(
                model = local,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(INLINE_VIDEO_HEIGHT),
            )
        }
        // 播放键：半透明黑底 + 白图标，压在任何画面上都看得清
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconPack.actionPlay,
                contentDescription = stringResource(R.string.chat_attachment_play_video),
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        }
        if (item.durationMs > 0L) {
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(PjmSpacing.Small),
                shape = RoundedCornerShape(AppShapes.bubbleTail + 4.dp),
                color = Color.Black.copy(alpha = 0.55f),
            ) {
                Text(
                    text = formatClock(item.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Tight, vertical = PjmSpacing.Micro),
                )
            }
        }
    }
}

/**
 * 音频：气泡内直接播。
 *
 * 播放键 + 进度条 + 时长，右侧一个「进播放器」入口（要歌词/倍速/队列时才需要）。
 * 播放状态来自 [ChatAudioController] —— 它挂在页面级，所以滚出屏幕再滚回来
 * 不会变成「没在播」。
 */
@Composable
private fun AudioAttachment(
    item: AttachmentUi,
    audio: ChatAudioController,
    iconPack: IconPack,
    onOpenPlayer: (AttachmentUi) -> Unit,
) {
    if (item.missing) {
        MissingAttachment(item = item)
        return
    }
    val state = audio.state
    val isCurrent = state.id == item.model.id
    val playing = isCurrent && state.playing
    val position = if (isCurrent) state.positionMs else 0L
    val duration = (if (isCurrent && state.durationMs > 0L) state.durationMs else item.durationMs).coerceAtLeast(0L)
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.inner,
        color = scheme.surface.copy(alpha = 0.62f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(scheme.primary)
                        .clickable {
                            // 库内音频同样按 File 播：ExoPlayer 只要一个路径
                            val file =
                                item.localFile
                                    ?: item.cabinetFile?.let { cabinetFileOf(context, it) }
                            file?.let { audio.toggle(item.model.id, it, item.durationMs) }
                        },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (playing) iconPack.actionPause else iconPack.actionPlay,
                    contentDescription =
                        stringResource(
                            if (playing) R.string.chat_attachment_pause else R.string.chat_attachment_play,
                        ),
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(PjmSpacing.Small))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = chatSp(14f)),
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 进度：只有这条在播时才填
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = PjmSpacing.Tight)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(scheme.onSurface.copy(alpha = 0.15f)),
                ) {
                    val fraction = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                    if (fraction > 0f) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth(fraction)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(scheme.primary),
                        )
                    }
                }
                Text(
                    text =
                        if (duration > 0L) {
                            formatClock(position) + " / " + formatClock(duration)
                        } else {
                            formatFileSize(item.size)
                        },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = chatSp(11f)),
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PjmSpacing.Hair),
                )
            }
            PjmIconButton(
                icon = iconPack.actionOpen,
                contentDescription = stringResource(R.string.chat_attachment_open_player),
                onClick = { onOpenPlayer(item) },
            )
        }
    }
}

/** 普通文件：类型图标 + 名字 + 大小；PDF/压缩包/文本点开进各自查看器 */
@Composable
private fun FileAttachment(
    item: AttachmentUi,
    iconPack: IconPack,
    onOpen: (AttachmentUi) -> Unit,
) {
    if (item.missing) {
        MissingAttachment(item = item)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().clip(AppShapes.inner).clickable { onOpen(item) },
        shape = AppShapes.inner,
        color = scheme.surface.copy(alpha = 0.62f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(AppShapes.iconBox)
                        .background(scheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = fileKindIcon(item.name, iconPack),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(PjmIconSize.Card),
                )
            }
            Spacer(Modifier.width(PjmSpacing.Small))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = chatSp(14f)),
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = fileSubtitle(item),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = chatSp(11f)),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 失效附件：说明它已经不在了。
 *
 * 不可点：点了也打不开，反而让用户以为「点一下能恢复」。
 */
@Composable
private fun MissingAttachment(item: AttachmentUi) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.inner,
        color = scheme.errorContainer.copy(alpha = 0.35f),
        border = BorderStroke(PjmStroke.Hairline, scheme.error.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = chatSp(14f)),
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.chat_attachment_missing),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = chatSp(11f)),
                    color = scheme.error,
                )
            }
        }
    }
}

/**
 * 文件副标题：类型 + 体积。
 *
 * 用 [Locale.ROOT] 而不是 `Locale.getDefault()`：扩展名是 ASCII，
 * 跟着系统语言走会在土耳其语环境下把 `.ai` 变成 `.aİ`（著名的 i/İ 大小写问题），
 * 而 Compose 的 lint 也会把「在组合期读默认语言」判成不可观察的状态。
 */
private fun fileSubtitle(item: AttachmentUi): String {
    val type =
        item.name
            .substringAfterLast('.', "")
            .uppercase(Locale.ROOT)
            .take(6)
    return if (type.isBlank()) formatFileSize(item.size) else "$type · " + formatFileSize(item.size)
}

/** 体积格式化：与资源柜各处共用同一套（不维护第二份） */
internal fun formatFileSize(bytes: Long): String = FileUtils.formatFileSize(bytes)

/**
 * 毫秒 → `m:ss` / `h:mm:ss`。
 *
 * 自己写而不是找现成的：播放器那套是「进度条用」的格式化，
 * 带上了总时长的对齐逻辑；气泡里的角标只要一个短字符串。
 */
internal fun formatClock(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

/** 文件类型图标：按扩展名挑一个能区分「这是什么」的 */
internal fun fileKindIcon(
    name: String,
    iconPack: IconPack,
) = when {
    FileUtils.isPdfFile(name) -> iconPack.catTexts
    FileUtils.isArchiveFile(name) -> iconPack.catOthers
    FileUtils.isAudioFile(name) -> iconPack.catAudios
    FileUtils.isVideoFile(name) -> iconPack.catVideos
    FileUtils.isTextFile(name) -> iconPack.catTexts
    FileUtils.isApkFile(name) -> iconPack.catOthers
    else -> iconPack.catOthers
}

/** 缩略图解码像素：与文件库 2~4 列时的档位一致，切换页面时能命中同一份内存缓存 */
private const val THUMB_PX = 320

/** 气泡里内联图片的高度：够看清内容，又不至于一条消息占满一屏 */
private val INLINE_IMAGE_HEIGHT = 180.dp

/** 视频封面高度：比图片矮一点，好和播放键的比例对上 */
private val INLINE_VIDEO_HEIGHT = 150.dp

/** 库内文件 → 磁盘文件（ExoPlayer 需要一个路径） */
private fun cabinetFileOf(
    context: android.content.Context,
    entity: com.dhhxfggg.pjm.data.model.FileEntity,
): java.io.File =
    com.dhhxfggg.pjm.domain.util.CabinetManager
        .getFileFromEntity(context, entity)
