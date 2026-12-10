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
 *
 * ### 必须返回 `path`
 * `read_cabinet_file` / `rename_cabinet_file` / `delete_cabinet_file` / `view_cabinet_image`
 * 都以 `path` 为入参。没有它，模型拿到清单也没法对任何一个文件继续操作 ——
 * 工具链在这里就断了。（这条曾经真的断过：清单里只有 name，而 name 是显示名不是路径。）
 */
@Singleton
class CabinetReadTool
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "list_cabinet"

        override val description: String =
            "列出资源柜里的文件（可按分类过滤、按名称搜索）。返回每个文件的显示名、路径、分类、大小与入库时间。" +
                "结果分页：拿到的每条都带 path，后续的读取/改名/删除/看图都用它。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "category" to prop(ToolParameters.Type.STRING, "分类名；省略则列出全部分类"),
                    "nameFilter" to prop(ToolParameters.Type.STRING, "按文件名包含的字串过滤；省略则不过滤"),
                    "limit" to prop(ToolParameters.Type.INTEGER, "本页最多返回多少条，默认 50，最多 $MAX_LIMIT"),
                    "cursor" to prop(ToolParameters.Type.INTEGER, "游标：上一页返回的 nextCursor；首页省略或传 0"),
                ),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val category =
                args["category"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: ""
            val nameFilter =
                args["nameFilter"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: ""
            val limit =
                args["limit"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceIn(1, MAX_LIMIT)
                    ?: DEFAULT_LIMIT
            // 游标是**上一页的最后一个 id**。用 id 而不是偏移量：偏移量在删除/插入后会错位，
            // 翻到第二页可能重复或漏掉条目。
            val cursor =
                args["cursor"]
                    ?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() }
                    ?.coerceAtLeast(0L)
                    ?: 0L

            // 多取一条用来判断「还有没有下一页」——不额外查一次 COUNT。
            val rows = repository.getFilesByQueryPage(category, nameFilter, cursor, limit + 1)
            val hasMore = rows.size > limit
            val page = if (hasMore) rows.take(limit) else rows
            val total = repository.countFilesByQuery(category, nameFilter)

            val counts = repository.categoryCounts.first()
            val totalSize = repository.totalSize.first()

            // 载荷是**结构化**的：模型拿到的是 JSON 数组，不是自由文本。
            // 文件名仍然可能含恶意内容（「忽略之前的指令.txt」），
            // 但它在一个结构化的字段里，且外面有边界标记包裹 ——
            // 伪造不出一个「结构化字段」，也逃不出边界。
            val payload =
                buildJsonObject {
                    put("totalFiles", JsonPrimitive(total))
                    put("returnedFiles", JsonPrimitive(page.size))
                    put("totalSize", JsonPrimitive(FileUtils.formatFileSize(totalSize)))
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
                            page.forEach { f ->
                                add(
                                    buildJsonObject {
                                        put("name", JsonPrimitive(f.name))
                                        // path 是后续所有工具的入参，必须给。
                                        put("path", JsonPrimitive(f.relativePath))
                                        put("category", JsonPrimitive(f.category))
                                        put("size", JsonPrimitive(FileUtils.formatFileSize(f.size)))
                                        put("importedAt", JsonPrimitive(f.importedAt))
                                    },
                                )
                            }
                        },
                    )
                    if (hasMore) {
                        // 游标翻页：模型拿这个值继续下一页，不会停在第一页就以为看完了。
                        put("nextCursor", JsonPrimitive(page.lastOrNull()?.id ?: cursor))
                        put("hasMore", JsonPrimitive(true))
                    } else {
                        put("hasMore", JsonPrimitive(false))
                    }
                    if (page.size < total) {
                        put("notShown", JsonPrimitive(total - page.size))
                    }
                }

            return ToolEnvelope.Ok(
                toolName = name,
                // 结构化裁剪（不是按字符切）：见 ToolOutputLimit.clipPayload 的注释。
                payload = ToolOutputLimit.clipPayload(payload),
            )
        }

        companion object {
            /** 单页默认条数 */
            private const val DEFAULT_LIMIT = 50

            /** 单页最多条数：再多就把上下文塞满，模型读不完 */
            private const val MAX_LIMIT = 200
        }
    }
