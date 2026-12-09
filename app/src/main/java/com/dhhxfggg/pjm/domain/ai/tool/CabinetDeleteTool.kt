package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 删除资源柜里的文件。
 *
 * 动作类别是 [AiActionClass.DELETE] —— **必须用户批准**，且批准是不可省的一步。
 * 这是 AI 能力里唯一不可撤销的一类：文件删了就没了。
 *
 * ### 为什么一次只能删一个
 * 批量删除让「批准」这一步失去意义：用户看到「删除 200 个文件」时很难真的核对，
 * 只能盲点。一次一个，摘要里能写清**具体哪个文件**，批准才是有意义的动作。
 *
 * ### 为什么摘要必须带文件名
 * 闸门的 summary 由代码生成（`删除数据：delete_cabinet_file`），
 * 但工具自己再返回一次被删文件的名字 —— 用户批准时看的是提议卡，
 * 那里应该显示「要删的是 X」，而不只是工具名。
 */
@Singleton
class CabinetDeleteTool
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "delete_cabinet_file"

        override val description: String =
            "删除资源柜里的**一个**文件。不可撤销，需要用户批准。一次只能删一个。"

        override val actionClass: AiActionClass = AiActionClass.DELETE

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "path" to prop(ToolParameters.Type.STRING, "库内相对路径"),
                    "confirmedName" to prop(ToolParameters.Type.STRING, "要删除文件的显示名，用于二次核对"),
                ),
                required = listOf("path", "confirmedName"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val path =
                args["path"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 path")
            val confirmedName =
                args["confirmedName"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.trim()
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 confirmedName")

            val entity =
                repository.getFileByPath(path)
                    ?: return ToolEnvelope.Error(toolName = name, message = "资源柜里没有这个文件：$path")

            // 名字对不上就拒绝：这是防「模型记错/被诱导删错文件」的一道硬校验。
            // 只有模型确实说出了要删的那个文件，才允许继续。
            if (entity.name != confirmedName) {
                return ToolEnvelope.Error(
                    toolName = name,
                    message = "名字不匹配：路径对应的文件叫「${entity.name}」，不是「$confirmedName」。请先用 list_cabinet 核对。",
                )
            }

            repository.deleteFile(entity)
            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("deleted", JsonPrimitive(true))
                        put("name", JsonPrimitive(entity.name))
                        put("category", JsonPrimitive(entity.category))
                    },
            )
        }
    }
