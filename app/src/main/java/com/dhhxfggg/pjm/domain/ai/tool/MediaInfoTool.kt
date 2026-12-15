package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.webkit.MimeTypeMap
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 媒体文件（视频、音频、图片）详细元数据查询工具。
 */
@Singleton
class MediaInfoTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "get_media_info"

        override val description: String =
            "查询资源柜中某个视频、音频或图片文件的详细元数据（如分辨率、宽高、时长、比特率、MIME类型、音频标签等）。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "path" to prop(ToolParameters.Type.STRING, "资源柜文件的相对路径或显示名（如 images/a.jpg 或 videos/b.mp4）"),
                ),
                required = listOf("path"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val path =
                args["path"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "必须提供 path 参数")

            val entity =
                repository.getFileByPath(path)
                    ?: repository.getFileByName(path)
                    ?: return ToolEnvelope.Error(toolName = name, message = "资源柜中没有找到该文件：$path")

            val file = CabinetManager.getFileFromEntity(context, entity)
            if (!file.exists()) {
                return ToolEnvelope.Error(toolName = name, message = "文件在磁盘上不存在：$path")
            }

            val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(entity.extension.lowercase()) ?: "application/octet-stream"
            val payload =
                buildJsonObject {
                    put("name", JsonPrimitive(entity.name))
                    put("path", JsonPrimitive(entity.relativePath))
                    put("category", JsonPrimitive(entity.category))
                    put("size", JsonPrimitive(FileUtils.formatFileSize(file.length())))
                    put("sizeBytes", JsonPrimitive(file.length()))
                    put("mimeType", JsonPrimitive(mimeType))

                    when {
                        mimeType.startsWith("image/") || entity.category == CabinetManager.CAT_IMAGES -> {
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, options)
                            put("width", JsonPrimitive(options.outWidth))
                            put("height", JsonPrimitive(options.outHeight))
                            put("imageMime", JsonPrimitive(options.outMimeType ?: mimeType))
                        }

                        mimeType.startsWith("video/") ||
                            mimeType.startsWith("audio/") ||
                            entity.category == CabinetManager.CAT_VIDEOS ||
                            entity.category == CabinetManager.CAT_AUDIOS ||
                            entity.category == CabinetManager.CAT_BILI_VIDEOS -> {
                            val retriever = MediaMetadataRetriever()
                            runCatching {
                                retriever.setDataSource(file.absolutePath)
                                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                                if (durationMs != null) {
                                    put("durationMs", JsonPrimitive(durationMs))
                                    put("durationSeconds", JsonPrimitive(durationMs / 1000f))
                                }
                                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                                if (width != null && height != null) {
                                    put("width", JsonPrimitive(width))
                                    put("height", JsonPrimitive(height))
                                }
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.let {
                                    put("bitrate", JsonPrimitive(it))
                                }
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.let {
                                    put("title", JsonPrimitive(it))
                                }
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.let {
                                    put("artist", JsonPrimitive(it))
                                }
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.let {
                                    put("album", JsonPrimitive(it))
                                }
                            }
                            runCatching { retriever.release() }
                        }
                    }
                }

            return ToolEnvelope.Ok(toolName = name, payload = ToolOutputLimit.clipPayload(payload))
        }
    }
