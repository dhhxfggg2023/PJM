package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.reader.TextDecoding
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 读取资源柜里某个文本文件的内容。
 *
 * 动作类别是 [AiActionClass.READ_CONTENT] —— 需要批准：
 * 文件正文是用户数据，不是元数据。
 *
 * ### 为什么只接受**库内相对路径**而不是任意路径
 * 若工具接受任意路径，模型就能让应用去读 `/data/...` 下的任何文件 ——
 * 那是一个通用的「读任意文件」漏洞，比读资源柜危险得多。
 * 这里只按 [FileRepository] 里的 `relativePath` 查找，
 * 查不到就报错，没有第二条路径可以绕。
 *
 * ### 为什么非文本文件明确拒绝
 * 图片/视频/音频没有「文本内容」可读。硬把二进制当 UTF-8 解码出来的是乱码，
 * 既浪费上下文又可能误导模型。要「看」图片是另一条能力，不该混在这里。
 */
@Singleton
class CabinetReadFileTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "read_cabinet_file"

        override val description: String =
            "读取资源柜里某个文本文件的正文。文件必须是库内的（用 list_cabinet 拿到的 path 相对路径），" +
                "且必须是文本类文件（txt/md/json/log/代码等）。图片、视频、音频无法读取正文。" +
                "文件比单次上限长时按 offset 翻页继续读（返回里的 truncated 表示后面还有）。"

        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "path" to prop(ToolParameters.Type.STRING, "库内相对路径（来自 list_cabinet 返回的 path 字段）"),
                    "maxChars" to prop(ToolParameters.Type.INTEGER, "最多返回多少字符，默认 4000"),
                    "offset" to prop(ToolParameters.Type.INTEGER, "从第几个字符开始读，默认 0。返回值里的 truncated 为 true 时用它翻页"),
                ),
                required = listOf("path"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val pathArgs =
                listOf("path", "relativePath", "name").mapNotNull { key ->
                    (args[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
                }
            if (pathArgs.distinct().size > 1) {
                return ToolEnvelope.Error(toolName = name, message = "path 参数存在冲突（path / relativePath / name 指向不同目标），请只保留 path。")
            }
            val path =
                pathArgs.firstOrNull()
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 path")
            val maxChars =
                args["maxChars"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceIn(200, MAX_CHARS)
                    ?: MAX_CHARS
            val offset =
                args["offset"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceAtLeast(0)
                    ?: 0

            // 只按 relativePath 精确查找，不再回退 getFileByName：
            // 审批键只绑定 relativePath，回退按名字命中同名/同名不同目录文件会绕过按路径授权。
            // 只按 relativePath 精确查找，不再回退 getFileByName：
            // 审批键只绑定 relativePath，回退按名字命中同名不同目录文件会绕过按路径授权。
            val entity =
                repository.getFileByPath(path)
                    ?: return ToolEnvelope.Error(
                        toolName = name,
                        message = "资源柜里没有这个文件：$path",
                    )

            if (!FileUtils.isTextFile(entity.name)) {
                return ToolEnvelope.Error(
                    toolName = name,
                    message = "「${entity.name}」不是文本文件，无法读取正文。",
                )
            }

            return withContext(Dispatchers.IO) {
                val file = CabinetManager.getFileFromEntity(context, entity)
                if (!file.exists()) {
                    return@withContext ToolEnvelope.Error(
                        toolName = name,
                        message = "文件在磁盘上不存在（可能已被外部删除）。",
                    )
                }
                // ### 先看体积，再读
                //
                // 截断必须在**读之前**做。读完之后再截是没用的：
                // 一个 500 MB 的 txt 全量读成 String 就是 500 MB 内存（UTF-16 还要翻倍），
                // 峰值轻松上 GB，进程直接被系统杀掉 —— 用户看到的是「AI 一读大文件就闪退」。
                //
                // 上限按字节算而不是字符数：一个字符在 UTF-8 里占 1–4 字节，
                // 用字节做闸才与实际内存占用对得上。
                val size = file.length()
                if (size > MAX_FILE_BYTES) {
                    val sizeMb = size / 1024 / 1024
                    val limitMb = MAX_FILE_BYTES / 1024 / 1024
                    return@withContext ToolEnvelope.Error(
                        toolName = name,
                        message = "文件太大（$sizeMb MB），这个工具只读不超过 $limitMb MB 的文本文件。",
                    )
                }
                val text =
                    runCatching {
                        val charset = TextDecoding.detectCharset(file)
                        file.readText(charset)
                    }.getOrElse { e ->
                        return@withContext ToolEnvelope.Error(
                            toolName = name,
                            message = "读取失败：${e.javaClass.simpleName}",
                        )
                    }

                // 按字符截断并如实说明：模型必须知道自己看到的是节选，
                // 而且必须**能取回后面的部分** —— 只能看到开头 4000 字的话，
                // 一个 1 MB 的日志对模型来说等于读不了（它只会回一句「文件太长」）。
                // 判据：有界输出必须配一条取回后续内容的路，否则只是把问题推给模型。
                if (text.isNotEmpty() && offset >= text.length) {
                    return@withContext ToolEnvelope.Error(
                        toolName = name,
                        message = "offset($offset) 超出文件长度（${text.length} 字符）；offset 应为 0 到 ${text.length - 1}",
                    )
                }
                val end = minOf(offset + maxChars, text.length)
                val body = text.substring(offset, end)
                val truncated = end < text.length
                val payload =
                    buildJsonObject {
                        put("name", JsonPrimitive(entity.name))
                        put("path", JsonPrimitive(entity.relativePath))
                        put("offset", JsonPrimitive(offset))
                        put("returnedChars", JsonPrimitive(body.length))
                        put("totalChars", JsonPrimitive(text.length))
                        put("truncated", JsonPrimitive(truncated))
                        put("content", JsonPrimitive(body))
                    }
                ToolEnvelope.Ok(
                    toolName = name,
                    payload = ToolOutputLimit.clipPayload(payload),
                )
            }
        }

        companion object {
            /**
             * 单个文本文件的最大字节数。
             *
             * 8 MB 是折中：够读完绝大多数日志、配置与代码文件，
             * 又不至于让一次工具调用吃掉整个堆。
             */
            private const val MAX_FILE_BYTES = 8L * 1024 * 1024

            /** 单次返回给模型的字符数上限，与工具输出的总上限对齐 */
            private const val MAX_CHARS = 4000
        }
    }
