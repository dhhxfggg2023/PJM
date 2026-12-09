package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.util.FileUtils
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 资源柜的只读查询工具。
 *
 * 动作类别是 [AiActionClass.READ_META] —— 只看元数据（名字、分类、大小、时间），**不读文件内容**，
 * 所以默认放行、不需要每次问用户。
 */
@Singleton
class CabinetReadTool
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "list_cabinet"

        override val description: String =
            "列出资源柜里的文件（可按分类过滤）。返回每个文件的显示名、分类、大小与入库时间。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "category" to prop(ToolParameters.Type.STRING, "分类名；省略则列出全部分类"),
                    "limit" to prop(ToolParameters.Type.INTEGER, "最多返回多少条，默认 50"),
                ),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val category =
                args["category"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
            val limit =
                args["limit"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceIn(1, 200)
                    ?: 50

            val files =
                if (category != null) {
                    repository.getFilesByCategory(category).first()
                } else {
                    repository.allFiles.first()
                }

            val counts = repository.categoryCounts.first()
            val total = repository.totalSize.first()

            // 载荷是**结构化**的：模型拿到的是 JSON 数组，不是自由文本。
            // 文件名仍然可能含恶意内容（「忽略之前的指令.txt」），
            // 但它在一个结构化的字段里，且外面有边界标记包裹 ——
            // 伪造不出一个「结构化字段」，也逃不出边界。
            val payload =
                buildJsonObject {
                    put("totalFiles", JsonPrimitive(files.size))
                    put("totalSize", JsonPrimitive(FileUtils.formatFileSize(total)))
                    put(
                        "categoryCounts",
                        buildJsonObject {
                            counts.entries.forEach { (key, value) ->
                                put(key, JsonPrimitive(value))
                            }
                        },
                    )
                    put(
                        "files",
                        buildJsonArray {
                            files.take(limit).forEach { f ->
                                add(
                                    buildJsonObject {
                                        put("name", JsonPrimitive(f.name))
                                        put("category", JsonPrimitive(f.category))
                                        put("size", JsonPrimitive(FileUtils.formatFileSize(f.size)))
                                        put("importedAt", JsonPrimitive(f.importedAt))
                                    },
                                )
                            }
                        },
                    )
                    if (files.size > limit) {
                        put("notListed", JsonPrimitive(files.size - limit))
                    }
                }

            return ToolEnvelope.Ok(
                toolName = name,
                // 结构化裁剪（不是按字符切）：见 ToolOutputLimit.clipPayload 的注释。
                payload = ToolOutputLimit.clipPayload(payload),
            )
        }
    }
