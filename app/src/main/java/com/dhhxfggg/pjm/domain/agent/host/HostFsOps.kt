package com.dhhxfggg.pjm.domain.agent.host

import com.dhhxfggg.pjm.domain.agent.AiWorkspace
import com.dhhxfggg.pjm.domain.net.DownloadNames
import com.dhhxfggg.pjm.domain.reader.TextDecoding
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 宿主能力总线里涉及工作区 / 压缩包 / 媒体 / 文档 / 知识库 / 界面的那组方法。
 *
 * 与 [HostCapabilityOps] 共用同一张句柄表、taint 与干跑记账；拆出来只为控制单文件规模。
 */
internal class HostFsOps(
    private val bus: HostCapabilityBus,
    private val platform: HostPlatform,
    private val dryRun: Boolean,
    private val handles: HandleTable,
    private val taint: TaintSet,
    private val emit: HostEmitter,
    private val pluginId: String,
) {
    suspend fun dispatch(
        method: String,
        args: JsonObject,
    ): JsonElement? =
        when (method) {
            HostMethods.WORKSPACE_LIST -> workspaceList(args)
            HostMethods.WORKSPACE_READ_TEXT -> workspaceReadText(args)
            HostMethods.WORKSPACE_WRITE_TEXT -> workspaceWriteText(args)
            HostMethods.WORKSPACE_DELETE -> workspaceDelete(args)
            HostMethods.WORKSPACE_EXPORT_FROM_CABINET -> workspaceExportFromCabinet(args)
            HostMethods.WORKSPACE_IMPORT_TO_CABINET -> workspaceImportToCabinet(args)
            HostMethods.ARCHIVE_LIST -> archiveList(args)
            HostMethods.ARCHIVE_EXTRACT -> archiveExtract(args)
            HostMethods.MEDIA_INFO -> mediaInfo(args)
            HostMethods.MEDIA_CONVERT_IMAGE -> mediaConvertImage(args)
            HostMethods.DOC_EXTRACT_TEXT -> docExtractText(args)
            HostMethods.KB_ADD_DOC -> kbAddDoc(args)
            HostMethods.UI_EMIT_FILE -> uiEmitFile(args)
            HostMethods.UI_PROGRESS -> uiProgress(args)
            else -> null
        }

    private fun workspaceList(args: JsonObject): JsonElement {
        val rel = args.stringArg("subDir").orEmpty()
        val items = runCatching { workspace().list(rel) }.getOrElse { throw HostCallException(it.message ?: "工作区路径非法") }
        return buildJsonArray { items.forEach { add(JsonPrimitive(it)) } }
    }

    private fun workspaceReadText(args: JsonObject): JsonElement {
        val rel = args.stringArg("path") ?: args.stringArg("relPath") ?: throw HostCallException("缺少 path")
        val bytes =
            runCatching { workspace().readBytes(rel) }.getOrElse { throw HostCallException(it.message ?: "工作区路径非法") }
                ?: throw HostCallException("工作区中没有该文件：" + rel.take(120))
        val handle = handles.put("ws", bytes, rel)
        return when (handle) {
            is HandleTable.PutResult.Rejected -> throw HostCallException(handle.reason)
            is HandleTable.PutResult.Ok ->
                buildJsonObject {
                    put("handleId", handle.id)
                    put("path", rel)
                    put("size", bytes.size)
                    put("summary", summaryOf(TextDecoding.decode(bytes)))
                }
        }
    }

    private fun workspaceWriteText(args: JsonObject): JsonElement {
        val rel = args.stringArg("path") ?: args.stringArg("relPath") ?: throw HostCallException("缺少 path")
        val content = args.stringArg("content") ?: args.stringArg("text") ?: throw HostCallException("缺少 content")
        if (dryRun) return dryRunAction("wouldWriteWorkspace")
        runCatching { workspace().writeText(rel, content) }.getOrElse { throw HostCallException(it.message ?: "工作区路径非法") }
        return JsonPrimitive(true)
    }

    private fun workspaceDelete(args: JsonObject): JsonElement {
        val rel = args.stringArg("path") ?: args.stringArg("relPath") ?: throw HostCallException("缺少 path")
        if (dryRun) return dryRunAction("wouldDeleteWorkspace")
        val deleted = runCatching { workspace().delete(rel) }.getOrElse { throw HostCallException(it.message ?: "工作区路径非法") }
        return JsonPrimitive(deleted)
    }

    private suspend fun workspaceExportFromCabinet(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val wsRel = sanitizeWorkspaceRel(args.stringArg("wsRelPath") ?: args.stringArg("target").orEmpty()) ?: throw HostCallException("wsRelPath 不合法")
        val content = platform.readContent(path, MAX_READ_CONTENT_BYTES) ?: throw HostCallException("资源柜中没有找到该文件")
        taint.recordNormalized(listOf(TextDecoding.decode(content.bytes)))
        if (dryRun) return dryRunAction("wouldExport")
        runCatching { workspace().writeBytes(wsRel, content.bytes) }.getOrElse { throw HostCallException(it.message ?: "工作区路径非法") }
        return buildJsonObject {
            put("ok", true)
            put("path", wsRel)
            put("size", content.bytes.size)
        }
    }

    private suspend fun workspaceImportToCabinet(args: JsonObject): JsonElement {
        val wsRel = sanitizeWorkspaceRel(args.stringArg("wsRelPath") ?: args.stringArg("path").orEmpty()) ?: throw HostCallException("wsRelPath 不合法")
        val name = sanitizeName(args.stringArg("name")) ?: wsRel.substringAfterLast('/')
        val category = validateCategory(args.stringArg("category"))
        val tags = args.stringListArg("tags")
        val bytes =
            runCatching { workspace().readBytes(wsRel) }.getOrElse { throw HostCallException(it.message ?: "工作区路径非法") }
                ?: throw HostCallException("工作区中没有该文件：" + wsRel.take(120))
        if (dryRun) return dryRunAction("wouldImport")
        return importJson(platform.importBytes(name, bytes, category, tags, true))
    }

    private suspend fun archiveList(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val listing = platform.archiveList(path)
        return buildJsonObject {
            put("ok", listing.ok)
            put("encrypted", listing.encrypted)
            put("entries", buildJsonArray { listing.entries.take(MAX_ARCHIVE_ENTRIES).forEach { add(JsonPrimitive(it)) } })
            listing.error?.let { put("error", it) }
        }
    }

    private suspend fun archiveExtract(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val entries = args.stringListArg("entries")
        if (dryRun) return dryRunAction("wouldExtract")
        return organizeJson(platform.archiveExtract(path, entries))
    }

    private suspend fun mediaInfo(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val info = platform.mediaInfo(path)
        return buildJsonObject { info.forEach { (k, v) -> put(k, v) } }
    }

    private suspend fun mediaConvertImage(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val maxWidth = (args.intArg("maxWidth") ?: 2048).coerceIn(16, 4096)
        val format = (args.stringArg("format") ?: "jpeg").lowercase().takeIf { it in setOf("jpeg", "jpg", "png", "webp") } ?: throw HostCallException("format 仅支持 jpeg/png/webp")
        val quality = (args.intArg("quality") ?: 85).coerceIn(1, 100)
        val category = validateCategory(args.stringArg("category"))
        val tags = args.stringListArg("tags")
        if (dryRun) return dryRunAction("wouldConvertImage")
        val bytes = platform.convertImage(path, maxWidth, format, quality) ?: throw HostCallException("图片转码失败：" + path.take(120))
        val name = path.substringAfterLast('/').substringBeforeLast('.') + "." + if (format == "jpeg") "jpg" else format
        return importJson(platform.importBytes(name, bytes, category, tags, true))
    }

    private suspend fun docExtractText(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val maxChars = (args.intArg("maxChars") ?: 8000).coerceIn(1, MAX_DOC_CHARS)
        val file = platform.resolveCabinetFile(path) ?: throw HostCallException("资源柜中没有找到该文件：" + path.take(120))
        val doc = platform.extractDocText(file, maxChars)
        if (!doc.ok) {
            return buildJsonObject {
                put("ok", false)
                put("error", doc.error ?: "无法解析文档")
            }
        }
        taint.recordNormalized(listOf(doc.text))
        val handle = handles.put("doc", doc.text.toByteArray(Charsets.UTF_8), path)
        val id = (handle as? HandleTable.PutResult.Ok)?.id
        return buildJsonObject {
            put("ok", true)
            doc.title?.let { put("title", it) }
            put("truncated", doc.truncated)
            id?.let { put("handleId", it) }
            put("preview", doc.text.take(200))
        }
    }

    private suspend fun kbAddDoc(args: JsonObject): JsonElement {
        val title = args.stringArg("title").orEmpty().trim()
        val content = args.stringArg("content") ?: throw HostCallException("缺少 content")
        if (content.length > MAX_KB_DOC_CHARS) throw HostCallException("content 超过知识库单文档上限")
        val source =
            args
                .stringArg("source")
                ?.trim()
                .orEmpty()
                .ifEmpty { "plugin:" + pluginId }
        if (dryRun) return dryRunAction("wouldAddDoc")
        val outcome = platform.kbAddDoc(title, content, source)
        return buildJsonObject {
            put("ok", outcome.ok)
            outcome.id?.let { put("id", it) }
            outcome.error?.let { put("error", it) }
        }
    }

    private fun uiEmitFile(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        if (dryRun) return dryRunAction("wouldEmitFile")
        emit.emitFile(path)
        return JsonPrimitive(true)
    }

    private fun uiProgress(args: JsonObject): JsonElement {
        val done = (args.longArg("done") ?: 0L).coerceAtLeast(0L)
        val total = (args.longArg("total") ?: 0L).coerceAtLeast(0L)
        val message = args.stringArg("message").orEmpty().take(200)
        if (!dryRun) emit.progress(done, total, message)
        return JsonPrimitive(true)
    }

    private fun dryRunAction(would: String): JsonObject {
        bus.recordAction(would)
        return buildJsonObject {
            put("ok", true)
            put("dryRun", true)
            put("would", would)
        }
    }

    private fun workspace(): AiWorkspace = runCatching { platform.workspaceFor(pluginId) }.getOrElse { throw HostCallException("工作区不可用：" + (it.message ?: "")) }

    private fun summaryOf(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(120)

    private fun sanitizeName(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { DownloadNames.sanitize(it) }

    private fun validateCategory(raw: String?): String? {
        val category = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (category !in CabinetCategories.CATEGORIES) throw HostCallException("分类不合法：" + category.take(40))
        return category
    }

    private fun sanitizeWorkspaceRel(raw: String): String? {
        val rel = raw.trim().replace('\\', '/').trimStart('/')
        if (rel.isEmpty() || rel.length > 400) return null
        if (rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return rel
    }

    private fun importJson(imported: ImportOutcome): JsonObject =
        buildJsonObject {
            put("ok", imported.ok)
            imported.path?.let { put("path", it) }
            imported.name?.let { put("name", it) }
            imported.category?.let { put("category", it) }
            put("size", imported.size)
            put("duplicate", imported.duplicate)
            imported.error?.let { put("error", DryRunTraceRedactor.redact(it)) }
        }

    private fun organizeJson(outcome: OrganizeOutcome): JsonObject =
        buildJsonObject {
            put("ok", outcome.ok)
            put("affected", outcome.affected)
            outcome.batchId?.let { put("batchId", it) }
            outcome.error?.let { put("error", DryRunTraceRedactor.redact(it)) }
        }

    companion object {
        const val MAX_READ_CONTENT_BYTES: Long = 4L * 1024 * 1024
        const val MAX_IMPORT_BYTES: Int = 16 * 1024 * 1024
        const val MAX_BATCH_ITEMS: Int = 20
        const val MAX_ARCHIVE_ENTRIES: Int = 500
        const val MAX_DOC_CHARS: Int = 20_000
        const val MAX_KB_DOC_CHARS: Int = 200_000
    }
}
