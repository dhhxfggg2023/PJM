package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 资源柜图书/文档（TXT、EPUB、DOCX、Markdown 等）摘要与大纲分析工具。
 */
@Singleton
class BookSummaryTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "get_book_summary"

        override val description: String =
            "解析并获取资源柜中图书/文档（TXT、EPUB、FB2、DOCX、Markdown）的章节目录大纲和前几章预览内容，用于总结或结构分析。"

        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT

        override val sessionGrantScope: SessionGrantScope = SessionGrantScope.PER_CABINET_FILE

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "path" to prop(ToolParameters.Type.STRING, "图书文件的库内相对路径（与 list_cabinet 返回的 path 字段一致）"),
                    "maxChapters" to prop(ToolParameters.Type.INTEGER, "最多包含多少个章节信息（默认 15）"),
                ),
                required = listOf("path"),
            )

        override suspend fun sessionGrantFileKey(args: Map<String, JsonElement>): String? {
            val path = resolveCabinetPathArg(args) ?: return null
            return repository.getFileByPath(path)?.relativePath
        }

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val path =
                resolveCabinetPathArg(args)
                    ?: return ToolEnvelope.Error(toolName = name, message = "必须提供有效的 path 参数（list_cabinet 返回的库内相对路径，且不与 relativePath/name 冲突）")

            val maxChapters =
                args["maxChapters"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceIn(1, 50)
                    ?: 15

            val entity =
                repository.getFileByPath(path)
                    ?: return ToolEnvelope.Error(toolName = name, message = "资源柜中没有找到该相对路径的文件：$path（path 需与 list_cabinet 返回的 path 字段一致）")

            val file = CabinetManager.getFileFromEntity(context, entity)
            if (!file.exists()) {
                return ToolEnvelope.Error(toolName = name, message = "图书文件在磁盘上不存在：$path")
            }

            val doc = BookLoader.load(file) ?: return ToolEnvelope.Error(toolName = name, message = "未能成功解析该图书格式：${file.name}")

            val payload =
                buildJsonObject {
                    put("name", JsonPrimitive(entity.name))
                    put("path", JsonPrimitive(entity.relativePath))
                    put("format", JsonPrimitive(doc.format.name))
                    put("totalChapters", JsonPrimitive(doc.chapters.size))
                    put("totalParagraphs", JsonPrimitive(doc.paragraphs.size))
                    put("size", JsonPrimitive(FileUtils.formatFileSize(file.length())))

                    val chapterList = doc.chapters.take(maxChapters)
                    put(
                        "chapters",
                        buildJsonArray {
                            chapterList.forEachIndexed { idx, ch ->
                                add(
                                    buildJsonObject {
                                        put("index", JsonPrimitive(idx + 1))
                                        put("title", JsonPrimitive(ch.title))
                                        put("startParagraph", JsonPrimitive(ch.startParagraph))
                                        put("level", JsonPrimitive(ch.level))
                                    },
                                )
                            }
                        },
                    )

                    val excerpt =
                        doc
                            .paragraphs
                            .take(30)
                            .joinToString("\n")
                            .take(1500)
                    put("excerptPreview", JsonPrimitive(excerpt))
                }

            return ToolEnvelope.Ok(toolName = name, payload = ToolOutputLimit.clipPayload(payload))
        }
    }
