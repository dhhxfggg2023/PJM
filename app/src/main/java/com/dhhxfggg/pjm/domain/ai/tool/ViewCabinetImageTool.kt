package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.guessImageMime
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.ImageBytes
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 看资源柜里的图片：把图像字节交给模型，让它真正"看见"图里的内容。
 *
 * 与 [RandomImageTool] 的区别：那个只返回文件名/路径（模型看不到画面），
 * 这个把图片字节随结果回喂给模型。图像按 base64 走多模态 `image_url`，
 * 开销大，所以动作类别是 [AiActionClass.READ_CONTENT]（需设置页开启读权限）。
 *
 * 取图两种方式，由模型根据用户的自然语言决定：
 *  - 给了 `paths`：按库内相对路径逐张取（来自 list_cabinet / pick_random_image）；
 *  - 没给 `paths`：随机取 `count` 张（默认 1，用户说几张就几张）。
 *
 * 只认 images 分类：按路径取时也要校验实体属于该分类，避免模型借路径读别的图。
 */
@Singleton
class ViewCabinetImageTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: FileRepository,
    ) : AiTool {
        override val name: String = "view_cabinet_image"

        override val description: String =
            "查看资源柜里的图片内容（模型能真正看到画面）。" +
                "给 paths 则看指定的图；不给则随机看 count 张（默认 1）。" +
                "可先看 list_cabinet 或 pick_random_image 拿到图片路径。"

        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "paths" to
                        prop(
                            ToolParameters.Type.ARRAY,
                            "库内图片的相对路径数组，来自 list_cabinet/pick_random_image；不填则随机取",
                            items = ToolParameters.Type.STRING,
                        ),
                    "count" to
                        prop(
                            ToolParameters.Type.INTEGER,
                            "随机取几张图，默认 1，最多 $MAX_COUNT；给了 paths 时忽略",
                        ),
                ),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            withContext(Dispatchers.IO) {
                val count =
                    args["count"]
                        ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                        ?.coerceIn(1, MAX_COUNT)
                        ?: 1

                val entities =
                    runCatching { resolveEntities(args, count) }.getOrDefault(emptyList())
                if (entities.isEmpty()) {
                    return@withContext ToolEnvelope.Error(
                        toolName = name,
                        message = "没有找到可查看的图片。可先用 list_cabinet 看图片库里有什么。",
                    )
                }

                val images = mutableListOf<ToolImage>()
                val described = mutableListOf<String>()
                // 分开记两种取不到的原因：文件没了与文件太大，对用户是两件事，
                // 混成一句「读不出来」会让人以为图被删了，而实际只是这一张太大。
                val missing = mutableListOf<String>()
                val tooLarge = mutableListOf<String>()
                for (entity in entities) {
                    val file = CabinetPaths.getFileByRelativePath(context, entity.relativePath)
                    val bytes = ImageBytes.forModel(file)
                    if (bytes == null) {
                        if (file.isFile) tooLarge.add(entity.name) else missing.add(entity.name)
                        continue
                    }
                    images.add(ToolImage(bytes = bytes, mimeType = guessImageMime(bytes)))
                    described.add("${entity.name}（${entity.relativePath}）")
                }
                if (images.isEmpty()) {
                    val reason =
                        when {
                            missing.isNotEmpty() && tooLarge.isNotEmpty() ->
                                "${missing.size} 张已不存在，${tooLarge.size} 张因体积过大读不了"
                            missing.isNotEmpty() -> "${missing.size} 张图片已不存在（可能已被外部删除）"
                            else -> "${tooLarge.size} 张图片体积过大，超出可读取上限"
                        }
                    return@withContext ToolEnvelope.Error(toolName = name, message = "$reason。")
                }

                val payload =
                    buildJsonObject {
                        put("viewed", JsonPrimitive(images.size))
                        put(
                            "images",
                            buildJsonArray {
                                described.forEach { add(JsonPrimitive(it)) }
                            },
                        )
                        // 部分取不到时如实说明，避免模型以为「你说的都在这」——
                        // 它若按「已全部附上」理解，会编造出没看到的那几张的内容。
                        if (missing.isNotEmpty() || tooLarge.isNotEmpty()) {
                            put(
                                "skipped",
                                JsonPrimitive(
                                    buildString {
                                        if (missing.isNotEmpty()) append("${missing.size} 张已不存在")
                                        if (tooLarge.isNotEmpty()) {
                                            if (isNotEmpty()) append("，")
                                            append("${tooLarge.size} 张体积过大未读取")
                                        }
                                    },
                                ),
                            )
                        }
                        put(
                            "note",
                            JsonPrimitive(
                                if (missing.isEmpty() && tooLarge.isEmpty()) {
                                    "下列图片已作为图像一同附上，请直接描述你看到的内容。"
                                } else {
                                    "下列图片已作为图像一同附上，请描述看到的内容；" +
                                        "未能附带的那几张不要臆测其内容，需要时如实说明没看到。"
                                },
                            ),
                        )
                    }
                ToolEnvelope.Ok(toolName = name, payload = payload, images = images)
            }

        /** 按 paths 取指定图片；无 paths 则随机取 count 张。都只认 images 分类。 */
        private suspend fun resolveEntities(
            args: Map<String, JsonElement>,
            count: Int,
        ): List<FileEntity> {
            val paths =
                (args["paths"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { p -> p.isNotBlank() } }
                    .orEmpty()
            if (paths.isNotEmpty()) {
                return paths.mapNotNull { path ->
                    repository
                        .getFileByPath(path)
                        ?.takeIf { it.category == CabinetManager.CAT_IMAGES && it.isImage }
                }
            }
            // 随机取：复用 repository 的单张随机（键集游标，O(log n)，避免连续重复），
            // 用 id 去重。图片再多也不会把整个分类读进内存。
            val picked = linkedMapOf<Long, FileEntity>()
            repeat(count) {
                repository.getRandomFileByCategory(CabinetManager.CAT_IMAGES)?.let { picked[it.id] = it }
            }
            return picked.values.toList()
        }

        companion object {
            private const val MAX_COUNT = 5
        }
    }
