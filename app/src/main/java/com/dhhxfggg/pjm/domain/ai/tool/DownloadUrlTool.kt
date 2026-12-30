package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.data.db.AgentDao
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.net.DownloadNames
import com.dhhxfggg.pjm.domain.net.DownloadRequest
import com.dhhxfggg.pjm.domain.net.DownloadResult
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.PjmResult
import com.dhhxfggg.pjm.domain.util.upsertLocked
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 从 http/https 地址下载一个文件，**直接放进资源柜**。
 *
 * ### 为什么不是「下载到手机的下载目录」
 * 这个应用的资源柜才是用户找东西的地方。存到公共下载目录里，
 * 用户还得到系统文件管理器里再搬一次 —— 那等于这个工具只做了一半。
 *
 * ### 动作类别为什么单列一档
 * 它同时是「联网」与「写库」：单看 [AiActionClass.SEARCH] 会让人以为
 * 开了联网就能让 AI 往库里塞文件；单看 [AiActionClass.WRITE_CONTENT]
 * 又会让「关了联网的人」照样被模型驱动去抓任意地址。
 * 见 [com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy.decisionFor]：
 * 这一档取两项里**更严**的那个。
 *
 * ### 为什么不许下载任意大小
 * 模型拟的地址可能指向一个几百 MB 的 ISO。上限 512 MB 是「够用」与
 * 「手机不会被一次工具调用写满」之间的取舍；真要下大文件，用户自己走界面。
 *
 * ### 重复下载
 * 同一地址调两次会得到两个副本（资源柜按内容分别保存）。
 * 这是有意的：工具语义是「把这份东西拿回来」，而不是「保证库里只有一份」。
 * 去重是查重工具的职责，不是下载器的。
 */
@Singleton
class DownloadUrlTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val downloader: SegmentedDownloader,
        private val fileDao: FileDao,
        private val agentDao: AgentDao,
        private val organizeTools: CabinetOrganizeTools,
    ) : AiTool {
        override val name: String = "download_url"

        override val description: String =
            "从 http/https 地址下载一个文件并存进资源柜。适合：用户给了一个直链，让你把文件存下来。" +
                "只支持直链；网页、登录墙后面的东西抓不到（那要用 read_web_page 读正文）。" +
                "单文件上限 512 MB，超过会被拒绝。"

        override val actionClass: AiActionClass = AiActionClass.DOWNLOAD

        /** 下载是慢工具：给 10 分钟，别让一次大文件被默认的 2 分钟判成超时 */
        override val timeoutMs: Long = 10 * 60 * 1000L

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "url" to prop(ToolParameters.Type.STRING, "http 或 https 直链"),
                    "name" to prop(ToolParameters.Type.STRING, "保存用的文件名（含扩展名）；不给就按地址推断"),
                    "headers" to prop(ToolParameters.Type.STRING, "可选请求头 Map；含 <pjm-credential> 时仅 HTTPS 443 同域注入"),
                    "category" to prop(ToolParameters.Type.STRING, "可选目标分类，须在现有分类白名单内"),
                    "tags" to prop(ToolParameters.Type.ARRAY, "可选标签列表，入库后自动打标", ToolParameters.Type.STRING),
                    "skipIfDuplicate" to prop(ToolParameters.Type.BOOLEAN, "按内容哈希查重，命中时跳过下载并返回已有路径（默认 true）"),
                ),
                required = listOf("url"),
            )

        /** URL 本身会离开本机；把用户文件正文拼进 query 也必须被出站审查看见。 */
        override fun outboundPayload(args: Map<String, JsonElement>): String? = args.string("url")

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val url = args.string("url") ?: return ToolEnvelope.Error(toolName = name, message = "缺少 url")
            val wanted = args.string("name")
            val headers = readHeaders(args) ?: return ToolEnvelope.Error(toolName = name, message = "headers 格式错误：值不能含换行")
            val category = args.string("category")?.takeIf { it.isNotBlank() }
            if (category != null && category !in CabinetCategories.CATEGORIES) {
                return ToolEnvelope.Error(toolName = name, message = "分类不合法：$category")
            }
            val tags =
                (args["tags"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { v -> v.isNotEmpty() } }
                    .orEmpty()
            val skipIfDuplicate = (args["skipIfDuplicate"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() != false

            val workDir = File(context.cacheDir, CACHE_DIR)
            if (!workDir.isDirectory && !workDir.mkdirs()) {
                return ToolEnvelope.Error(toolName = name, message = "无法创建临时目录")
            }
            // 每次调用一个独立子目录：两次并发下载同名文件不会互相覆盖，
            // finally 里整体删掉，也不会有残留。
            val work = File(workDir, UUID.randomUUID().toString())
            if (!work.mkdirs()) return ToolEnvelope.Error(toolName = name, message = "无法创建临时目录")

            try {
                // 先叫一个占位名：真正的名字要等响应头回来才知道（Content-Disposition）
                val placeholder = File(work, PLACEHOLDER)
                val result =
                    downloader.download(
                        DownloadRequest(url = url, target = placeholder, maxBytes = MAX_BYTES, headers = headers),
                    )
                return when (result) {
                    is DownloadResult.Failure -> ToolEnvelope.Error(toolName = name, message = result.message())
                    is DownloadResult.Success -> {
                        val fileName = DownloadNames.sanitize(wanted.orEmpty()) ?: result.suggestedName ?: PLACEHOLDER
                        val file =
                            if (result.file == placeholder) {
                                val renamed = File(work, fileName)
                                placeholder.renameTo(renamed)
                                if (renamed.isFile) renamed else placeholder
                            } else {
                                result.file
                            }
                        import(file, fileName.ifBlank { file.name }, bytes = result.bytes, connections = result.connections, category = category, tags = tags, skipIfDuplicate = skipIfDuplicate)
                    }
                }
            } finally {
                work.deleteRecursively()
            }
        }

        /**
         * 写进资源柜。
         *
         * 用 [CabinetManager.digestFileToEntity] 而不是分享入库那条 [CabinetManager] 之外的路：
         * 它是「名字 → 实体」的唯一出口（按内容嗅探真实类型、分配物理名、边写边算指纹），
         * 自己拼路径迟早会漏掉其中一步。
         */
        private suspend fun import(
            file: File,
            fileName: String,
            bytes: Long,
            connections: Int,
            category: String?,
            tags: List<String>,
            skipIfDuplicate: Boolean,
        ): ToolEnvelope {
            val outcome =
                FileInputStream(file).use { input ->
                    CabinetManager.digestFileToEntity(
                        context = context,
                        fileName = fileName,
                        inputStream = input,
                        expectedSize = file.length(),
                    )
                }
            val entity =
                when (outcome) {
                    is PjmResult.Failure -> return ToolEnvelope.Error(toolName = name, message = "下载完成但入库失败：" + outcome.message)
                    is PjmResult.Success -> outcome.data
                }
            if (skipIfDuplicate) {
                val dup = entity.contentHash?.let { agentDao.findByContentHash(it) }
                if (dup != null) {
                    return ToolEnvelope.Ok(
                        toolName = name,
                        payload =
                            buildJsonObject {
                                put("path", JsonPrimitive(dup.relativePath))
                                put("name", JsonPrimitive(dup.name))
                                put("category", JsonPrimitive(dup.category))
                                put("size", JsonPrimitive(dup.size))
                                put("duplicate", JsonPrimitive(true))
                            },
                    )
                }
            }
            val saved = if (category != null) entity.copy(category = category) else entity
            fileDao.upsertLocked(saved)
            if (tags.isNotEmpty()) organizeTools.manageTags(listOf(saved.relativePath), tags, emptyList())
            CabinetManager.triggerRefresh()
            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        // 隐性契约：path 必须能被 read_cabinet_file / delete_cabinet_file 直接用
                        put("path", JsonPrimitive(saved.relativePath))
                        put("name", JsonPrimitive(saved.name))
                        put("category", JsonPrimitive(saved.category))
                        put("size", JsonPrimitive(saved.size))
                        put("downloadedBytes", JsonPrimitive(bytes))
                        put("connections", JsonPrimitive(connections))
                    },
            )
        }

        private fun readHeaders(args: Map<String, JsonElement>): Map<String, String>? {
            val obj = args["headers"] as? JsonObject ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            for ((key, value) in obj) {
                val v = (value as? JsonPrimitive)?.content ?: return null
                if (key.isBlank() || v.contains('\r') || v.contains('\n')) return null
                out[key] = v
            }
            return out
        }

        private fun Map<String, JsonElement>.string(key: String): String? {
            val raw = (this[key] as? JsonPrimitive)?.content ?: return null
            val trimmed = raw.trim()
            return if (trimmed.isEmpty()) null else trimmed
        }

        private companion object {
            const val CACHE_DIR = "ai_download"

            /** 占位名：扩展名不影响入库（会按内容嗅探），只是给 rename 一个落点 */
            const val PLACEHOLDER = "download.bin"

            /** 模型驱动的下载上限：512 MB */
            const val MAX_BYTES = 512L * 1024 * 1024
        }
    }
