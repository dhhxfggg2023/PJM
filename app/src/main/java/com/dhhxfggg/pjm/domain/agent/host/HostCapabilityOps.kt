package com.dhhxfggg.pjm.domain.agent.host

import com.dhhxfggg.pjm.domain.net.DownloadNames
import com.dhhxfggg.pjm.domain.reader.TextDecoding
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * `pjm.cabinet.*` / `workspace.*` / `archive.*` / `media.*` / `doc.*` / `kb.*` / `ui.*` 的实现。
 *
 * 拆出来只是为了让 [HostCapabilityBus] 的路由与安全判定保持可读；总线把权限集合、
 * 句柄表、taint 与平台适配器传进来一起用。所有写库动作在 [dryRun] 时只记模拟动作。
 */
internal class HostCapabilityOps(
    private val bus: HostCapabilityBus,
    private val platform: HostPlatform,
    private val dryRun: Boolean,
    private val handles: HandleTable,
    private val taint: TaintSet,
    private val emit: HostEmitter,
    private val allowHosts: Set<String>,
    private val netFetch: HostNetFetch?,
    private val pluginId: String,
) {
    suspend fun dispatch(
        method: String,
        args: JsonObject,
    ): JsonElement =
        when (method) {
            HostMethods.CABINET_QUERY -> cabinetQuery(args)
            HostMethods.CABINET_READ_CONTENT -> cabinetReadContent(args)
            HostMethods.CABINET_IMPORT_URL -> cabinetImportUrl(args)
            HostMethods.CABINET_IMPORT_BATCH -> cabinetImportBatch(args)
            HostMethods.HTTP_REQUEST_TO_HANDLE -> httpRequestToHandle(args)
            HostMethods.CABINET_IMPORT_FROM_HANDLE -> cabinetImportFromHandle(args)
            HostMethods.CABINET_RENAME -> cabinetRename(args)
            HostMethods.CABINET_MOVE_CATEGORY -> cabinetMoveCategory(args)
            HostMethods.CABINET_SET_TAGS -> cabinetSetTags(args)
            HostMethods.CABINET_TRASH -> cabinetTrash(args)
            else -> fsOps().dispatch(method, args) ?: throw HostCallException("未知的宿主能力：" + method.take(64))
        }

    private suspend fun cabinetQuery(args: JsonObject): JsonElement {
        val params = CabinetQueryParams.parse(args)
        val page = platform.query(params)
        return buildJsonObject {
            put("items", buildJsonArray { page.items.forEach { add(itemJson(it)) } })
            put("total", page.total)
            put("limit", params.limit)
            page.nextCursor?.let { put("nextCursor", it) }
            put("hasMore", page.nextCursor != null)
        }
    }

    private fun itemJson(item: CabinetItem): JsonObject =
        buildJsonObject {
            put("path", item.path)
            put("name", item.name)
            put("category", item.category)
            put("size", item.size)
            put("ext", item.ext)
        }

    private suspend fun cabinetReadContent(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val content = platform.readContent(path, HostFsOps.MAX_READ_CONTENT_BYTES) ?: throw HostCallException("资源柜中没有找到该文件：" + path.take(120))
        // 记录 taint：之后任何出站（http.request / importUrl / importBatch）都会与它比对
        val text = if (content.bytes.isNotEmpty()) TextDecoding.decode(content.bytes) else ""
        taint.recordNormalized(listOf(text))
        val handle = handles.put("cab", content.bytes, content.name)
        return when (handle) {
            is HandleTable.PutResult.Rejected -> throw HostCallException(handle.reason)
            is HandleTable.PutResult.Ok ->
                buildJsonObject {
                    put("handleId", handle.id)
                    put("name", content.name)
                    put("size", content.bytes.size)
                    put("summary", summaryOf(text))
                }
        }
    }

    private fun summaryOf(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(120)

    private suspend fun cabinetImportUrl(args: JsonObject): JsonElement {
        val url = args.stringArg("url")?.trim().orEmpty()
        if (url.isEmpty()) throw HostCallException("缺少 url")
        val headers = readHeaders(args["headers"])
        val opts = args["opts"] as? JsonObject ?: args
        val name = sanitizeName(opts.stringArg("name"))
        val category = validateCategory(opts.stringArg("category"))
        val tags = opts.stringListArg("tags")
        val skip = (opts["skipIfDuplicate"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() != false
        val outbound =
            buildString {
                append(url)
                    .append('\n')
                    .append(headers.entries.joinToString("\n") { it.key + ": " + it.value })
                    .append('\n')
                    .append(args.toString())
            }
        requireAllowedHost(url)
        bus.checkOutbound(outbound)
        if (dryRun) return dryRunAction("wouldImport")
        return importFromUrl(url, headers, name, category, tags, skip)
    }

    private suspend fun importFromUrl(
        url: String,
        headers: Map<String, String>,
        requestedName: String?,
        category: String?,
        tags: List<String>,
        skipIfDuplicate: Boolean,
    ): JsonElement {
        val fetch = netFetch ?: throw HostCallException("当前运行没有网络出口，无法 importUrl")
        val outcome = fetch(url, "GET", headers, null, DEFAULT_NET_TIMEOUT_MS)
        if (!outcome.ok) {
            return buildJsonObject {
                put("ok", false)
                put("error", DryRunTraceRedactor.redact(outcome.error ?: "下载失败"))
            }
        }
        val bytes = outcome.bytes ?: throw HostCallException("下载响应为空")
        if (bytes.size > HostFsOps.MAX_IMPORT_BYTES) throw HostCallException("文件超过插件导入上限")
        val finalUrl = outcome.finalUrl ?: url
        val name = requestedName ?: nameFromUrl(finalUrl) ?: "download.bin"
        val imported = platform.importBytes(name, bytes, category, tags, skipIfDuplicate)
        return importJson(imported)
    }

    private suspend fun cabinetImportBatch(args: JsonObject): JsonElement {
        val items = (args["items"] as? JsonArray) ?: throw HostCallException("缺少 items 数组")
        if (items.isEmpty()) throw HostCallException("items 不能为空")
        if (items.size > HostFsOps.MAX_BATCH_ITEMS) throw HostCallException("单次 importBatch 最多 " + HostFsOps.MAX_BATCH_ITEMS + " 项")
        val results =
            buildJsonArray {
                for (item in items) {
                    val obj = item as? JsonObject ?: throw HostCallException("items 的每一项必须是对象")
                    val url = obj.stringArg("url")?.trim().orEmpty()
                    if (url.isEmpty()) throw HostCallException("items 项缺少 url")
                    val headers = readHeaders(obj["headers"])
                    val name = sanitizeName(obj.stringArg("name"))
                    val category = validateCategory(obj.stringArg("category")) ?: validateCategory(args.stringArg("category"))
                    val tags = obj.stringListArg("tags").ifEmpty { args.stringListArg("tags") }
                    val skip = (obj["skipIfDuplicate"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() != false
                    val outbound = buildString { append(url).append('\n').append(headers.entries.joinToString("\n") { it.key + ": " + it.value }) }
                    requireAllowedHost(url)
                    bus.checkOutbound(outbound)
                    if (dryRun) {
                        add(dryRunAction("wouldImport"))
                    } else {
                        add(importFromUrl(url, headers, name, category, tags, skip))
                    }
                }
            }
        return buildJsonObject {
            put("results", results)
            put("count", results.size)
        }
    }

    private suspend fun cabinetImportFromHandle(args: JsonObject): JsonElement {
        val id = args.stringArg("handleId") ?: throw HostCallException("缺少 handleId")
        val entry = handles.get(id) ?: throw HostCallException("句柄不存在或已释放：" + id.take(24))
        val opts = args["opts"] as? JsonObject ?: args
        val name = sanitizeName(opts.stringArg("name")) ?: sanitizeName(entry.summary) ?: "handle.bin"
        val category = validateCategory(opts.stringArg("category"))
        val tags = opts.stringListArg("tags")
        val skip = (opts["skipIfDuplicate"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() != false
        if (dryRun) return dryRunAction("wouldImport")
        return importJson(platform.importBytes(name, entry.bytes, category, tags, skip))
    }

    /** `http.requestToHandle`：抓取响应存句柄，供 `html.selectByRef` / `cabinet.importFromHandle` 使用。 */
    private suspend fun httpRequestToHandle(args: JsonObject): JsonElement {
        val url = args.stringArg("url")?.trim().orEmpty()
        if (url.isEmpty()) throw HostCallException("缺少 url")
        val headers = readHeaders(args["headers"])
        val method = (args.stringArg("method") ?: "GET").trim().uppercase()
        if (method != "GET" && method != "POST") throw HostCallException("http.requestToHandle 只支持 GET/POST")
        val body = args.stringArg("body")
        val outbound =
            buildString {
                append(url)
                    .append('\n')
                    .append(headers.entries.joinToString("\n") { it.key + ": " + it.value })
                    .append('\n')
                    .append(body.orEmpty())
            }
        requireAllowedHost(url)
        bus.checkOutbound(outbound)
        if (dryRun) return dryRunAction("wouldHttpRequest")
        val fetch =
            netFetch ?: return buildJsonObject {
                put("ok", false)
                put("error", "当前运行没有网络出口")
            }
        val outcome = fetch(url, method, headers, body, DEFAULT_NET_TIMEOUT_MS)
        if (!outcome.ok) {
            return buildJsonObject {
                put("ok", false)
                put("error", DryRunTraceRedactor.redact(outcome.error ?: "请求失败"))
            }
        }
        val bytes = outcome.bytes ?: ByteArray(0)
        if (bytes.size > HostFsOps.MAX_IMPORT_BYTES) throw HostCallException("响应超过单次上限")
        val handle = handles.put("resp", bytes, finalNameOf(outcome.finalUrl ?: url))
        return when (handle) {
            is HandleTable.PutResult.Rejected -> throw HostCallException(handle.reason)
            is HandleTable.PutResult.Ok ->
                buildJsonObject {
                    put("ok", true)
                    put("handleId", handle.id)
                    put("status", outcome.status)
                    put("size", bytes.size)
                    outcome.contentType?.let { put("contentType", DryRunTraceRedactor.redact(it.take(120))) }
                    put("url", outcome.finalUrl ?: url)
                }
        }
    }

    private fun finalNameOf(url: String): String = nameFromUrl(url) ?: "response.bin"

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

    private suspend fun cabinetRename(args: JsonObject): JsonElement {
        val path = args.stringArg("path")?.trim().orEmpty()
        if (path.isEmpty()) throw HostCallException("缺少 path")
        val newName = sanitizeName(args.stringArg("newName")) ?: throw HostCallException("newName 不合法")
        if (dryRun) return dryRunAction("wouldRename")
        return organizeJson(platform.rename(path, newName))
    }

    private suspend fun cabinetMoveCategory(args: JsonObject): JsonElement {
        val paths = pathsOf(args)
        val category = validateCategory(args.stringArg("category")) ?: throw HostCallException("category 不合法")
        if (dryRun) return dryRunAction("wouldMoveCategory")
        return organizeJson(platform.moveCategory(paths, category))
    }

    private suspend fun cabinetSetTags(args: JsonObject): JsonElement {
        val paths = pathsOf(args)
        val tags = args["tags"] as? JsonObject
        val add = tags?.stringListArg("add").orEmpty().ifEmpty { args.stringListArg("add") }
        val remove = tags?.stringListArg("remove").orEmpty().ifEmpty { args.stringListArg("remove") }
        if (add.isEmpty() && remove.isEmpty()) throw HostCallException("需要 add 或 remove 标签")
        if (dryRun) return dryRunAction("wouldSetTags")
        return organizeJson(platform.setTags(paths, add, remove))
    }

    private suspend fun cabinetTrash(args: JsonObject): JsonElement {
        val paths = pathsOf(args)
        if (dryRun) return dryRunAction("wouldTrash")
        return organizeJson(platform.trash(paths))
    }

    private fun pathsOf(args: JsonObject): List<String> {
        val paths =
            args.stringListArg("paths").ifEmpty {
                args
                    .stringArg("path")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { listOf(it) }
                    .orEmpty()
            }
        if (paths.isEmpty()) throw HostCallException("缺少 paths")
        if (paths.size > HostFsOps.MAX_BATCH_ITEMS) throw HostCallException("paths 过多（上限 " + HostFsOps.MAX_BATCH_ITEMS + "）")
        return paths
    }

    private fun organizeJson(outcome: OrganizeOutcome): JsonObject =
        buildJsonObject {
            put("ok", outcome.ok)
            put("affected", outcome.affected)
            outcome.batchId?.let { put("batchId", it) }
            outcome.error?.let { put("error", DryRunTraceRedactor.redact(it)) }
        }

    private fun dryRunAction(would: String): JsonObject {
        bus.recordAction(would)
        return buildJsonObject {
            put("ok", true)
            put("dryRun", true)
            put("would", would)
        }
    }

    private fun readHeaders(element: JsonElement?): Map<String, String> {
        val obj = element as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((key, value) in obj) {
            val v = (value as? JsonPrimitive)?.content ?: throw HostCallException("请求头值必须是字符串")
            if (key.isBlank() || v.contains('\r') || v.contains('\n') || key.contains('\r') || key.contains('\n')) {
                throw HostCallException("请求头格式错误")
            }
            out[key] = v
        }
        return out
    }

    private fun sanitizeName(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { DownloadNames.sanitize(it) }

    private fun validateCategory(raw: String?): String? {
        val category = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (category !in CabinetCategories.CATEGORIES) throw HostCallException("分类不合法：" + category.take(40))
        return category
    }

    private fun nameFromUrl(url: String): String? = runCatching { url.toHttpUrlOrNull()?.let { DownloadNames.fromUrl(it) } }.getOrNull()

    /** 显式校验目标主机：未声明的域名一律不发请求（抓取器逐跳重定向校验仍是最后一道防线）。 */
    private fun requireAllowedHost(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: throw HostCallException("不是合法的 http/https 地址")
        if (parsed.scheme != "https" && parsed.scheme != "http") throw HostCallException("只允许 http/https 地址")
        val host = parsed.host.lowercase()
        if (allowHosts.isNotEmpty() && host !in allowHosts) throw HostCallException("目标主机不在 allow_hosts 白名单：" + host.take(80))
    }

    private fun sanitizeWorkspaceRel(raw: String): String? {
        val rel = raw.trim().replace('\\', '/').trimStart('/')
        if (rel.isEmpty() || rel.length > 400) return null
        if (rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return rel
    }

    private fun fsOps(): HostFsOps =
        HostFsOps(
            bus = bus,
            platform = platform,
            dryRun = dryRun,
            handles = handles,
            taint = taint,
            emit = emit,
            pluginId = pluginId,
        )

    companion object {
        const val DEFAULT_NET_TIMEOUT_MS: Long = 15_000
    }
}

/** 错误文本回给脚本前的兜底脱敏：绝不把裸凭据拼进返回值。 */
internal object DryRunTraceRedactor {
    private val SECRET_PATTERN = Regex("(?i)(authorization|cookie|token|api[_-]?key)\\s*[:=]\\s*[^\\s;&\\\",}]+")

    fun redact(text: String): String =
        text
            .replace(SECRET_PATTERN) { it.groupValues[1] + "=***" }
}
