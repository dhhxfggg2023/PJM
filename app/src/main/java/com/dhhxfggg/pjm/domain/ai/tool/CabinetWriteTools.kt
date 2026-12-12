package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 修改资源柜里文件的**显示名**（不动磁盘上的 UUID 文件名）。
 *
 * 动作类别是 [AiActionClass.WRITE_CONTENT] —— 需要批准。
 * 这是风险最低的写操作：可撤销（再改一次即可）、不删数据、不移动文件。
 */
@Singleton
class CabinetRenameTool
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "rename_cabinet_file"

        override val description: String =
            "修改资源柜里某个文件的显示名。只改库内显示名，不动磁盘文件名，也不会移动文件。"

        override val actionClass: AiActionClass = AiActionClass.WRITE_CONTENT

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "path" to prop(ToolParameters.Type.STRING, "库内相对路径"),
                    "newName" to prop(ToolParameters.Type.STRING, "新的显示名"),
                ),
                required = listOf("path", "newName"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val path =
                args["path"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 path")
            val newName =
                args["newName"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "newName 不能为空")

            val entity =
                repository.getFileByPath(path)
                    ?: return ToolEnvelope.Error(toolName = name, message = "资源柜里没有这个文件：$path")

            val old = entity.name
            repository.updateDisplayName(entity.relativePath, newName)
            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("path", JsonPrimitive(entity.relativePath))
                        put("oldName", JsonPrimitive(old))
                        put("newName", JsonPrimitive(newName))
                    },
            )
        }
    }

/**
 * 从资源柜里随机挑一张图片，**只返回引用，不读内容**，并且**直接发到这条回答下面**。
 *
 * 动作类别是 [AiActionClass.READ_META] —— 挑一张图不涉及读内容，
 * 返回的名字/路径都是元数据，默认放行。
 *
 * ### 为什么这条工具要和「看图」分开
 * 「发一张图给我」只需要知道**发哪一张**，不需要知道图里画了什么。
 * 把图片字节塞进模型上下文既昂贵（一张图动辄上千 token）又没有意义 ——
 * 模型并不需要理解它才能把图发出去。
 *
 * ### 为什么回执里必须带 `sent`
 * `sent` 是 ChatService 认「这个文件要发给用户」的字段（见 `collectSentFiles`）。
 * 以前只回 `files`，模型以为挑完就完事了，用户那边什么都收不到 ——
 * 真机反馈「还是没法发图片给我」正是这个。
 * 现在一次调用同时完成「挑」和「发」，不再依赖模型再补一次 `send_file_to_user`。
 * 真要**看**内容（分析图片）时才走 `view_cabinet_image` 那条读内容的路。
 */
@Singleton
class RandomImageTool
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "pick_random_image"

        override val description: String =
            "从资源柜的图片库里随机挑一张图**发给用户**：图会以图片卡片出现在你的回答下方，" +
                "用户点开能看大图。用于「随便发张图给我」这类请求。" +
                "本工具不读取图片内容（你不知道图里画了什么）；要分析图片内容请用 view_cabinet_image。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf("category" to prop(ToolParameters.Type.STRING, "分类，默认 images")),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val category =
                args["category"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
                    ?: CabinetCategories.CAT_IMAGES

            // 用仓库里已有的键集随机取，不要 `getFilesByCategory().first()`：
            // 后者会把该分类的全部实体读进内存只为了取一条，
            // 图片库上千条时这一次工具调用就要几 MB 内存。
            val picked =
                repository.getRandomFileByCategory(category)
                    ?: return ToolEnvelope.Ok(
                        toolName = name,
                        payload = buildJsonObject { put("empty", JsonPrimitive(true)) },
                    )
            val count = repository.categoryCounts.first()[category] ?: 0

            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("empty", JsonPrimitive(false))
                        put("count", JsonPrimitive(count))
                        // 隐性契约：ChatService 靠 `sent` 把这张图挂到这条回答下面
                        // （见 collectSentFiles / sentPayloadObject）。只回 files 的话
                        // 模型以为挑完就算发了，用户那边什么都收不到 ——
                        // 真机反馈「还是发不了图给我」正是这个。
                        put("sent", JsonPrimitive(picked.relativePath))
                        put("name", JsonPrimitive(picked.name))
                        put("size", JsonPrimitive(picked.size))
                        put("category", JsonPrimitive(picked.category))
                        put("hint", JsonPrimitive("这张图已经发给用户了，回答里提一句即可，不用再调别的工具。"))
                        put(
                            "files",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("name", JsonPrimitive(picked.name))
                                        put("path", JsonPrimitive(picked.relativePath))
                                        put("category", JsonPrimitive(picked.category))
                                        put("size", JsonPrimitive(picked.size))
                                    },
                                )
                            },
                        )
                    },
            )
        }
    }
