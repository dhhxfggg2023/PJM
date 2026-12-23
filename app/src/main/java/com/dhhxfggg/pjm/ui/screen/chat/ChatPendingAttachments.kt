package com.dhhxfggg.pjm.ui.screen.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.ai.ChatAttachment
import com.dhhxfggg.pjm.domain.ai.MAX_LOCAL_ATTACHMENT_BYTES
import com.dhhxfggg.pjm.domain.ai.OutgoingAttachment
import com.dhhxfggg.pjm.domain.ai.readBytesCapped
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.ImageBytes
import com.dhhxfggg.pjm.ui.component.FileThumbnail
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.chatSp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 还在输入框里、没发出去的一个附件。
 *
 * ### 为什么字节不急着读
 * 相册一次能选九张，每张几 MB —— 选完立刻全读进内存就是几十 MB 常驻，
 * 而用户完全可能选完又删掉几张。所以相册图只留一个 URI，
 * **点发送那一刻**才读。文档也是同一个道理，但它要先读一点元信息（名字、大小）
 * 才好显示，所以走 [readPickedFileMeta]。
 *
 * @property cabinetEntity 非 null = 这个附件是库里的文件，只记引用
 * @property bytes 已读好的字节（库里选出来后又复制到本地的情况用不到，先留着口子）
 * @property uri 还没读的字节
 *
 * ### 为什么标 @Immutable（O11）
 * `bytes` 只在构造时写入、发送时只读，绝不原地修改（相册入口也只放 uri 不放 bytes）。
 * 标 `@Immutable` 让输入栏每敲一个字时未变的缩略图行都能跳过重组。
 */
@Immutable
internal data class PendingAttachment(
    val key: Long,
    val name: String,
    val kind: ChatAttachment.Kind,
    val size: Long,
    val mime: String? = null,
    val cabinetEntity: FileEntity? = null,
    val uri: Uri? = null,
    val bytes: ByteArray? = null,
) {
    /** 输入框上方那排小图里显示什么 */
    val isCabinet: Boolean get() = cabinetEntity != null
}

/** 读一个 URI 的展示名与大小（系统选择器给的 URI 拿不到文件路径，只能查这几列） */
internal suspend fun readPickedFileMeta(
    context: Context,
    uri: Uri,
): Triple<String, Long, String?>? =
    withContext(Dispatchers.IO) {
        runCatching {
            val mime = context.contentResolver.getType(uri)
            var name: String? = null
            var size = 0L
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                    }
                }
            val display = name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty().ifBlank { "附件" }
            Triple(display, size, mime)
        }.getOrNull()
    }

/**
 * 把一个 URI 读成字节；失败或超过 [MAX_LOCAL_ATTACHMENT_BYTES] 返回 null。
 *
 * 不能直接 `readBytes()`：系统选择器不保证先查过大小，相册入口更是没做大小校验 ——
 * 一个几百 MB 的文件或几十 MB 的原图会被整块塞进堆直接 OOM。
 * 这里边读边计数，超限立刻放弃（provider 报的元数据大小可能为 0 或过期，不能只信它）。
 */
internal suspend fun readPickedBytes(
    context: Context,
    uri: Uri,
): ByteArray? =
    withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytesCapped() }
        }.getOrNull()
    }

/**
 * 待发送附件 → 真正发出去的东西。
 *
 * 失败的一个都不发，但要**分开报告**：某一张图读不出来时，
 * 直接把整条消息拒掉会让用户对着「点了没反应」发呆。
 */
internal suspend fun resolvePending(
    context: Context,
    pending: List<PendingAttachment>,
): Pair<List<OutgoingAttachment>, Int> {
    val out = mutableListOf<OutgoingAttachment>()
    var failed = 0
    pending.forEach { item ->
        val cabinet = item.cabinetEntity
        if (cabinet != null) {
            out.add(
                OutgoingAttachment.Cabinet(
                    relativePath = cabinet.relativePath,
                    displayName = item.name,
                    size = item.size,
                    mime = item.mime,
                ),
            )
            return@forEach
        }
        val bytes = item.bytes ?: item.uri?.let { readPickedBytes(context, it) }
        // 读不出来、超过上限、或超出大小上限的字节都不发：直接拒掉这一份，别把几百 MB 的 base64 顶给模型。
        if (bytes == null || bytes.isEmpty() || bytes.size.toLong() > MAX_LOCAL_ATTACHMENT_BYTES) {
            failed++
        } else {
            // 图片要缩：原图直接 base64 进请求会顶爆体积上限，而模型看图
            // 不需要原始分辨率（见 ImageBytes）。
            val payload =
                if (item.kind == ChatAttachment.Kind.Image) ImageBytes.shrink(bytes) else bytes
            out.add(OutgoingAttachment.Bytes(displayName = item.name, bytes = payload, mime = item.mime))
        }
    }
    return out to failed
}

/** 待发送附件的本地唯一键（同一份文件可以被选两次，键不能按名字生成） */
internal fun nextPendingKey(): Long = PENDING_KEY_SEQUENCE.incrementAndGet()

private val PENDING_KEY_SEQUENCE =
    java.util.concurrent.atomic
        .AtomicLong(0)

/** 把相册选出来的 URI 变成待发送附件：读元信息、挡掉超过上限的原图（OOM 防线）。 */
internal suspend fun resolveAlbumPicks(
    context: Context,
    uris: List<Uri>,
): Pair<List<PendingAttachment>, Int> {
    var tooLarge = 0
    val added =
        uris.mapNotNull { uri ->
            val meta = readPickedFileMeta(context, uri) ?: return@mapNotNull null
            if (meta.second > MAX_LOCAL_ATTACHMENT_BYTES) {
                tooLarge++
                return@mapNotNull null
            }
            PendingAttachment(
                key = nextPendingKey(),
                name = meta.first,
                kind = ChatAttachment.Kind.of(meta.first, meta.third),
                size = meta.second,
                mime = meta.third,
                uri = uri,
            )
        }
    return added to tooLarge
}

/** 输入框上方那排待发送的附件，每个右上角带一个移除按钮 */
@Composable
internal fun PendingAttachmentStrip(
    items: List<PendingAttachment>,
    iconPack: IconPack,
    onRemove: (PendingAttachment) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    LazyRow(
        modifier = modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Hair),
        horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
    ) {
        items(items, key = { it.key }) { item ->
            Box {
                PendingThumb(item = item, iconPack = iconPack)
                // 移除按钮压在缩略图右上角外侧一点：放里面会盖住图的主体
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable { onRemove(item) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconPack.actionClose,
                        contentDescription = stringResource(R.string.chat_attachment_remove),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(PjmIconSize.Inline),
                    )
                }
            }
        }
    }
}

@Composable
private fun PendingThumb(
    item: PendingAttachment,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.size(THUMB_SIZE),
        shape = AppShapes.inner,
        color = scheme.surfaceVariant.copy(alpha = 0.4f),
    ) {
        val cabinet = item.cabinetEntity
        val localImage =
            item.uri?.takeIf { item.kind == ChatAttachment.Kind.Image }
        when {
            cabinet != null && (cabinet.isImage || FileUtils.isVideoFile(cabinet.name)) ->
                FileThumbnail(cabinet, size = 160, crossfade = true, modifier = Modifier.fillMaxWidth().size(THUMB_SIZE))
            localImage != null ->
                AsyncImage(
                    model = localImage,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().size(THUMB_SIZE),
                )
            else ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Hair),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = fileKindIcon(item.name, iconPack),
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(PjmIconSize.Card),
                    )
                    Text(
                        text =
                            item.name
                                .substringAfterLast('.', "")
                                .uppercase()
                                .take(4)
                                .ifBlank { "文件" },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = chatSp(10f)),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = PjmSpacing.Micro),
                    )
                }
        }
    }
}

/** 缩略图边长：一排能放下五六个，又不至于小到看不出是张图 */
private val THUMB_SIZE = 56.dp
